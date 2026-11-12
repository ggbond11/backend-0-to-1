# W5 公众号草稿：从输入 URL 到页面出现

> 状态：初稿，待配图、待补仓库链接
> 目标字数：约 4500 字（正文约 3800 字 + 图表）
> 素材来源：`docs/network-request-lifecycle.md`、`labs/week05-network/notes/curl-v-notes.md`、两次 `curl -w` 实测
> 发布提醒：公众号不渲染 Markdown 表格与 Mermaid，正文里的示意图和表格建议做成 6 张图，排版时用图片替代。

---

## 标题（三选一）

1. **从输入 URL 到页面出现：一个请求的完整旅程**
2. 面试常问的「输入 URL 后发生了什么」，我写了个 TCP 服务器跑了一遍
3. 一个请求要花几个 RTT？我用 `curl -w` 把网速慢拆成了 5 段

推荐第 1 个：搜索属性强，适合做系列第一篇。

## 摘要（发布时填「摘要」栏）

DNS、TCP、TLS、HTTP 各花多久？卡住时先查哪一段？这篇是我 W5 的实验记录：手写 TCP Echo Server，用 `curl -v` 拆报文，用 `curl -w` 拆时间。

## 配图清单

| 图 | 内容 | 来源 |
|---|---|---|
| 封面 | 一张请求旅程路线图：浏览器 → DNS → TCP → TLS → HTTP → 服务端 → 响应 | 用 Figma / Excalidraw 重画 |
| 图 1 | 七步全景图 | 正文「先看全景」 |
| 图 2 | 三次握手时序图 | 正文「TCP」 |
| 图 3 | `curl -v` 输出标注版（`>` / `<` / `*` 三种前缀） | 终端截图 + 箭头标注 |
| 图 4 | 缺空行导致服务端阻塞的实验截图 | 终端截图 |
| 图 5 | 两条 `curl -w` 数据的堆叠条形图 | 本机 vs 公网 |
| 图 6 | 「用户看到什么 → 先查什么」排查表 | 表格转图 |
| 图 7（可选） | Echo Server 运行截图，`active=1 → 0` | 终端截图 |

---

# 正文

「在浏览器输入 URL 后发生了什么？」

这道题我背过很多遍标准答案：DNS 解析、TCP 三次握手、发送 HTTP 请求、服务器返回 HTML、浏览器渲染。

背完之后，我还是不知道三件事：

- 页面慢的时候，到底该查哪一段？
- 为什么 `localhost` 明明起了服务，却提示连接不上？
- HTTP 报文里那个「空行」，少了为什么会卡住？

这周我没有继续背，而是写了一个几十行的 TCP Echo Server，用 `curl -v` 看报文，用 `curl -w` 把一次真实请求的时间拆开。

这篇文章就是实验记录。看完你至少能回答：一个请求经过哪些站、每站花多久、失败时先查哪里。

## 01 先看全景：一个请求要过七道关

```text
浏览器
  │ ① DNS：pagehub.com → 203.0.113.10
  ▼
DNS 解析器
  │ ② TCP 三次握手（1 RTT）
  ▼
服务器 :443
  │ ③ TLS 握手（1~2 RTT，HTTPS 才有）
  │ ④ HTTP 请求：请求行 + 请求头 + 空行 [+ body]
  ▼
Nginx / 应用
  │ ⑤ 路由 → 业务逻辑 → 数据库 / 缓存
  ▼
  │ ⑥ HTTP 响应：状态行 + 响应头 + 空行 + body
  │ ⑦ keep-alive 复用，或四次挥手关闭
  ▼
浏览器渲染
```

一句话版本：

> DNS → TCP → TLS → HTTP 请求 → 服务端处理 → HTTP 响应 → 复用或关闭。

把每一站的「耗时、能否缓存、失败表现」列出来，排查时就不会乱：

| 步骤 | 典型耗时 | 能否缓存 | 失败时用户看到 |
|---|---|---|---|
| DNS | 0 ~ 几十 ms，命中缓存≈0 | 能，受 TTL 限制 | 「找不到服务器」 |
| TCP 握手 | 1 RTT | 能，连接池 / keep-alive 复用后为 0 | 转圈超时，或「连接被拒绝」 |
| TLS 握手 | 1 RTT（TLS 1.3）~ 2 RTT（1.2） | 能，会话复用可到 0 RTT | 证书警告页、`SSL_ERROR` |
| HTTP 请求 | 通常一个上行包 | 不能 | — |
| 服务端处理 | 微秒 ~ 秒级 | 能，页面缓存 / 接口缓存 | 502 / 504 / 500 |
| HTTP 响应 | 1 RTT + 传输时间 | 能，`Cache-Control` / `ETag` / CDN | 白屏、内容不全 |
| 四次挥手 | 1~2 RTT，用户基本无感 | — | 短连接过多会耗尽本地端口 |

首次访问一个 HTTPS 页面，粗略预算是 **3~4 个 RTT 才开始收到数据**：

```text
DNS    0 ~ 1 次往返（通常被缓存，按 0 算）
TCP    1 RTT
TLS    1 ~ 2 RTT
HTTP   1 RTT + 服务端处理时间
------------------------------
合计   3 ~ 4 RTT
```

第二次访问同一个站点，TCP 和 TLS 都能复用，就只剩 `1 RTT + 处理时间`。

这就是「首屏慢、刷新快」最朴素的原因。

## 02 第一站 DNS：把名字换成 IP

浏览器先要知道 `pagehub.com` 是哪台机器。

DNS 查询分两种：

- **递归查询**：你问本地解析器「答案是什么」，它负责跑完全程，最后只给你结果。浏览器对本地解析器就是递归。
- **迭代查询**：本地解析器去问根服务器，根说「去问 .com」；再问 .com，它说「去问这个域名的权威服务器」。一路被「转介」。

解析结果会按 TTL 缓存在浏览器、操作系统、本地解析器里。所以「换了域名解析为什么不生效」，第一反应应该是 **TTL 还没过期**，而不是服务器坏了。

`curl -v` 会把解析结果打出来：

```text
* Host localhost:8000 was resolved.
* IPv6: ::1
* IPv4: 127.0.0.1
*   Trying [::1]:8000...
* Connected to localhost (::1) port 8000
```

这里有个我真实踩过的坑：**`localhost` 不一定等于 `127.0.0.1`**。

在 macOS 上，`localhost` 会同时解析出 `::1`（IPv6）和 `127.0.0.1`（IPv4），而 `curl` 优先尝试 `::1`。如果你的服务端只绑定了 IPv4：

```java
new ServerSocket(9000, 50, InetAddress.getByName("127.0.0.1"))
```

那客户端用 `localhost` 就会连 `::1` 失败，表现为「服务明明启动了，就是连不上」。

要么让服务端监听双栈，要么测试时明确写 `127.0.0.1`。我现在的实验脚本一律写死 IPv4，就是为了排除这个变量。

## 03 第二站 TCP：三次握手到底在确认什么

DNS 拿到 IP 之后，浏览器要和服务器建立 TCP 连接。

```text
客户端                                服务端
  │ ──────── SYN (seq=x) ───────────▶ │  我想连你，我的初始序列号是 x
  │ ◀── SYN + ACK (seq=y, ack=x+1) ── │  可以，我的序列号是 y，收到你的 x
  │ ──────── ACK (ack=y+1) ─────────▶ │  收到你的 y
  │                                    │
  │ ═════════ 连接建立，开始传数据 ═════════
```

三次握手真正干了两件事：

1. **确认双方的收发能力都正常。** 第一次客户端能发、服务端能收；第二次服务端能发、客户端能收；第三次客户端能发、服务端能收，且服务端确认「客户端收到了我的 SYN」。
2. **同步双方的初始序列号。** TCP 靠序列号保证有序、去重、重传，这个起点必须双方都确认。

为什么不是两次？两次其实已经能证明双向可达（SYN 到了、SYN+ACK 也回来了），但**服务端还不知道客户端有没有收到自己的序列号**。更现实的原因是：网络上可能飘着一条**历史重复的 SYN**，两次握手会让服务端单方面建立一条无效连接，三次才能让客户端用 ACK 否决它。

在 `curl -v` 里，这一段的边界非常清楚：

```text
*   Trying 127.0.0.1:8000...
* Connected to localhost (127.0.0.1) port 8000
```

`Trying` 表示 SYN 发出去了，`Connected` 表示收到了 SYN+ACK 并回了 ACK。

失败时有两种完全不同的表现：

| 现象 | 含义 | 常见原因 |
|---|---|---|
| `Connection refused` | 对端回了 RST | 端口没人监听、服务没起、绑错地址 |
| 一直 `Trying` 然后超时 | SYN 被丢弃，没有回应 | 防火墙、安全组、网络不通 |

「拒绝」是有人明确告诉你「此路不通」；「超时」是根本没人理你。排查方向完全不同。

## 04 第三站 TLS：HTTPS 到底加密了什么

如果是 HTTPS，TCP 连上之后还要做 TLS 握手。

TLS 1.3 通常 **1 个 RTT**，TLS 1.2 通常 **2 个 RTT**。握手主要做三件事：

1. 协商协议版本和加密套件；
2. 服务端出示证书链，客户端验证「这个公钥是不是真的属于这个域名」；
3. 双方协商出会话密钥，之后的 HTTP 报文全部走加密通道。

很多人以为 HTTPS 是「整个网络都加密了」，其实不是。**加密的是 HTTP 的内容，不是连接本身的存在。**

| 内容 | HTTPS 下是否可见 |
|---|---|
| 请求方法、路径、头、Cookie、body | 加密，中间人看不到 |
| 服务器 IP、端口 | 可见，不然包没法路由 |
| 域名（SNI） | 默认可见（除非启用 ECH） |
| 流量大小、时间、连接频率 | 可见，可被分析 |

所以 HTTPS 防的是「内容被偷看 / 被篡改」，防不了「别人知道你访问了哪个 IP、大概多大的流量」。

证书验证失败时，`curl` 会直接报错，例如 `SSL certificate problem` 或 `curl: (60)`。浏览器更严格，会给整个页面加红色警告。这时候不要点「继续访问」，先看证书是不是过期、域名不匹配、或者链路中间有人。

## 05 第四站 HTTP：报文其实只有四段

TCP/TLS 建立好之后，浏览器才开始说「HTTP」。

用 `curl -v` 请求一个本地服务，输出是这样的：

```text
> GET / HTTP/1.1
> Host: localhost:8000
> User-Agent: curl/8.7.1
> Accept: */*
>
* Request completely sent off
< HTTP/1.0 200 OK
< Server: SimpleHTTP/0.6 Python/3.9.6
< Date: Thu, 12 Nov 2026 09:41:31 GMT
< Content-type: text/html; charset=utf-8
< Content-Length: 5262
<
{ [5262 bytes data]
```

`>` 是客户端发出去的，`<` 是服务端发回来的，`*` 是 curl 自己的提示。三者不要混着看。

（后面 `nc` 实验里响应是 5311 字节，这里是 5262。不是抄错：两次运行之间目录里多了文件，`Content-Length` 只对同一次响应负责。）

一条 HTTP 请求只有四段：

1. **请求行**：`GET / HTTP/1.1`，方法 + 路径 + 版本；
2. **请求头**：一行一个 `Key: Value`；
3. **空行**：一个单独的 `CRLF`，表示「头到此结束」；
4. **请求体**：GET 通常没有，POST/PUT 才有。

响应也是四段：状态行、响应头、空行、响应体。

### 那个空行，为什么不能少

HTTP/1.1 是文本协议，没有长度前缀。服务端读请求只能一行一行读：

```text
读请求行 → 读头（一行一个）→ 遇到空行：头结束 → 按 Content-Length 读 body
```

我做了个反证实验：用 `nc` 手写请求，故意不发最后的空行。

```bash
( printf 'GET / HTTP/1.1\r\nHost: localhost\r\n'; sleep 4 ) | nc -w 2 localhost 8000
# 4 秒内收到 0 字节，服务端日志里也没有这条请求
```

服务端一直在等「头结束」的信号。它不是慢，是根本不知道你已经说完了。

补上空行就正常：

```bash
printf 'GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' | nc localhost 8000
```

注意最后是 `\r\n\r\n`：**最后一行的 CRLF + 一个空的 CRLF**，不是「两个换行符」这么随意。

### Content-Length 负责 body 有多长

空行告诉服务端「头结束了」，但如果有 body，还得告诉它「body 有多长」。

```bash
printf 'POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello' \
  | nc -w 3 localhost 8000
```

`Content-Length: 5` 对应后面的 `hello` 五个字节。

一个常见 bug：**`Content-Length` 是字节数，不是字符数**。一个中文字符在 UTF-8 里通常占 3 个字节，用 `String.length()` 去算就会少算，服务端读 body 会一直等剩下的字节，直到超时。

### 4xx 也有 body

我原本以为 404 就是「一个错误码」。实际抓包发现：

```text
HTTP/1.0 404 File not found
Content-Type: text/html;charset=utf-8
Content-Length: 469

<HTML>...错误页面...</HTML>
```

状态码和 body 是两件独立的事。浏览器能显示漂亮的 404 页面，靠的就是这段 body。

另外，`curl -I` 发的是 `HEAD` 请求：只要响应头，不要 body。它适合检查资源是否存在、缓存是否命中，不适合验证内容。

> 一个提醒：实验里我用的是 Python 自带的 `http.server`。它对「缺 Host」「缺空行但连接关闭」都很宽容，甚至照样回 200。**它是观察报文的好玩具，不是校验协议的好参照。** 真正严格的服务器（Nginx / Tomcat）会返回 400。

## 06 第五站 服务端：从 socket 到数据库

报文到了服务端，应用开始干活。为了看清这一层，我用 Java 写了个最小的 TCP Echo Server：

```java
try (ServerSocket server = new ServerSocket(
        9000, 50, InetAddress.getByName("127.0.0.1"))) {

    while (true) {
        Socket socket = server.accept();
        pool.execute(() -> handle(socket));
    }
}

static void handle(Socket socket) {
    try (socket;
         BufferedReader in = new BufferedReader(
                 new InputStreamReader(socket.getInputStream(), UTF_8));
         PrintWriter out = new PrintWriter(
                 new OutputStreamWriter(socket.getOutputStream(), UTF_8), true)) {

        String line;
        while ((line = in.readLine()) != null) {
            out.println(line);
        }
    }
}
```

（省略了 import 和异常处理，完整代码在仓库 `labs/week05-network/`。）

代码很短，但让我真正理解了三件事。

**第一，TCP 是字节流，不是消息流。**

`read()` 读到多少字节就是多少字节，它不知道你的一条「消息」在哪结束。我这个 Echo Server 靠 `readLine()` 以换行符划边界；如果客户端不发 `\n`，服务端就一直阻塞。

真实协议要么用分隔符（HTTP 的头用 CRLF），要么用长度前缀（`Content-Length`），要么像 WebSocket 那样定义帧格式。**「TCP 会帮我分好包」是错的。**

**第二，一个连接一个线程，扩展不了。**

第一版我用 `new Thread` 处理每个连接，10 个客户端就是 10 个线程，1000 个就是 1000 个。线程有栈内存、上下文切换成本，连接数一上来就撑不住。

后来换成固定线程池：

```java
ExecutorService pool = Executors.newFixedThreadPool(8);
```

连接排队，线程数可控。但线程池也只是「把问题往后推」：如果 8 个线程都阻塞在 `readLine()`，第 9 个连接就只能等。这正是 W6 要讲的 IO 多路复用要解决的问题。

**第三，没有超时，线程会被永久占住。**

客户端连上但不说话，`readLine()` 会一直等。正确做法是 `socket.setSoTimeout(5000)`，超时抛 `SocketTimeoutException`，释放线程。

这是我这个实验故意留下的缺陷。写出来才发现，「连接数上去了但服务没响应」很多时候不是 CPU 不够，而是线程全卡在等 IO。

## 07 第六站 响应与关闭：keep-alive 还是四次挥手

响应发完，连接不一定马上关。

HTTP/1.1 默认 **keep-alive**：同一个连接可以连续发多个请求，省掉后面的 TCP 和 TLS 握手。浏览器打开一个页面要请求 HTML、CSS、JS、图片，复用连接能省掉大量 RTT。

HTTP/1.0 默认短连接，响应完就关。我在实验里抓到的响应是 `HTTP/1.0 200 OK`，所以 `curl` 提示 `assume close after body`。

关闭连接要四次挥手：

```text
客户端                                服务端
  │ ──────── FIN ───────────────────▶ │  我没数据要发了
  │ ◀─────── ACK ──────────────────── │  收到
  │                                    │  （服务端可能还有数据要发）
  │ ◀─────── FIN ──────────────────── │  我也发完了
  │ ──────── ACK ───────────────────▶ │  收到
  │                                    │
  │  主动关闭方进入 TIME_WAIT（2MSL）
```

为什么是四次？因为 TCP 是全双工的，两个方向要分别关闭。客户端说「我不发了」，不代表服务端也「不发了」。

主动关闭的一方会进入 `TIME_WAIT`，等 2MSL。作用有两个：

1. 如果最后一个 ACK 丢了，还能重发；
2. 让这条旧连接的迟到报文在网络里消失，不会串到新连接上。

高并发短连接会产生大量 `TIME_WAIT`，占满本地端口。正确的解法是连接池 / keep-alive，而不是把 `TIME_WAIT` 调成 0——那会破坏 TCP 的可靠性。

## 08 把时间拆开：curl -w 怎么定位慢在哪

知道流程还不够，关键是**慢的时候知道查哪一段**。

`curl -w` 可以按时间点输出每个阶段：

```bash
FMT="dns=%{time_namelookup}s tcp=%{time_connect}s tls=%{time_appconnect}s \
ttfb=%{time_starttransfer}s total=%{time_total}s code=%{http_code} size=%{size_download}B\n"

curl -o /dev/null -s -w "$FMT" http://localhost:8000/
curl -o /dev/null -s -w "$FMT" https://example.com
```

> 这里必须用双引号：单引号里的 `\` + 换行会原样保留，输出会断成两行；双引号里 shell 做行连接，`\n` 仍留给 curl 解释。

我跑出来的两条真实数据：

```text
# 本机 HTTP
dns=0.000007s tcp=0.000207s tls=0.000000s ttfb=0.001999s total=0.002030s code=200 size=5311B

# 公网 HTTPS
dns=0.079628s tcp=0.235026s tls=1.499287s ttfb=1.814339s total=1.814568s code=200 size=577B
```

**注意：这些字段是累计时间点，不是每段耗时。**

- `time_connect` 已经包含 DNS；
- `time_appconnect` 包含 DNS + TCP；
- `time_starttransfer` 包含前面全部。

要算单段，必须做减法：

> 本机这条是 5311 字节，前面 `curl -v` 是 5262 字节，同样是两次运行之间目录变了。看时间字段时不用纠结 body 大小。

| 指标 | 计算 | 公网这条 |
|---|---|---|
| DNS | `time_namelookup` | 0.08s |
| TCP | `time_connect - time_namelookup` | 0.16s |
| TLS | `time_appconnect - time_connect` | **1.26s** |
| 请求到首字节 | `time_starttransfer - time_appconnect` | 0.32s |
| 内容传输 | `time_total - time_starttransfer` | ≈0.00s |

这条数据里，TLS 占了总耗时 1.81s 的七成。结论很明确：**问题在 TLS 握手，不在 DNS，也不在服务端业务。**

这时候该去查证书链、看是不是走了代理、看 TLS 版本和会话复用，而不是一头扎进数据库慢查询。

本机那条 `tls=0`，是因为根本没走 HTTPS；`total` 几乎就是服务端处理时间。两条数据放在一起，正好说明「没有基线，就不要谈快慢」。

## 09 页面打不开时，我按这个顺序查

```text
1. DNS 能解析吗？        dig example.com +short；curl -v 有没有 resolved
2. TCP 端口通吗？        Trying / Connected；refused 还是 timeout
3. TLS 证书有问题吗？    openssl s_client -connect host:443 -servername host
4. HTTP 状态码是多少？   curl -i；4xx 查请求，5xx 查服务端
5. 服务端收到请求了吗？  有日志 = 网络层 OK，问题在应用内部
6. 下游 / 数据库慢吗？   curl -w 看 ttfb 和 total 的差
```

对应到用户看到的现象：

| 卡在哪 | 用户看到 | 你先查 |
|---|---|---|
| DNS | 「找不到服务器」 | 域名解析、TTL、hosts |
| TCP 被拒 | 「连接被拒绝」 | 服务是否启动、端口、监听地址 |
| TCP 超时 | 长时间转圈后超时 | 防火墙、安全组、路由 |
| TLS | 证书警告 / 接口报错 | 证书有效期、域名匹配、代理 |
| 4xx | 页面正常但提示无权限 / 不存在 | 请求参数、登录态、路由 |
| 5xx | 错误页 / JSON error | 服务端日志、异常栈 |
| 服务端慢 | 白屏转圈，最终可能 504 | 慢查询、下游超时、线程池 |

这张表最大的价值不是「背下来」，而是**把「网站打不开」拆成六步可验证的检查**。每问一次，范围就小一半。

## 10 回到我的项目：这些知识接下来怎么用

我今年在做一个内容社区项目 PageHub，从命令行版开始，后面要上线成 Web 服务。

这次实验对应的位置是：

| 旅程里的步骤 | PageHub 里谁会用 |
|---|---|
| DNS | 上线域名时配 A / CNAME，切域名看 TTL |
| TCP | HikariCP 连接池、Nginx `keepalive` |
| TLS | 证书续期、HTTP 强制跳 HTTPS |
| HTTP 报文 | 接口设计：方法、状态码、`Content-Type`、`Content-Length` |
| 服务端处理 | Controller → Service → Repository |
| 缓存 | `ETag`、`Cache-Control`、Redis |

W6 我要把现在的阻塞版 Echo Server 改成 NIO 单线程版，用 `Selector` 处理多连接，再用 `jstack` 对比两种方案的线程数。

W8 会手写一个能解析 HTTP 请求的只读服务，把今天讲的「请求行 → 头 → 空行 → body」真正实现一遍。

那时候再回头看这篇文章，应该会有第二次理解。

## 实验环境

- macOS，`curl 8.7.1`
- JDK 21，`ServerSocket` + `Executors.newFixedThreadPool`
- 本机服务端：`python3 -m http.server 8000`（Python 3.9.6）
- 公网样本：`https://example.com`

## 最后

写完这个 Echo Server，我最大的收获不是多背了几个名词，而是脑子里有了一张**可以逐段排查的图**。

以前看到「网站打不开」，第一反应是「重启一下」。现在会先问：

- 是名字没解析出来，还是连接没建立？
- 是证书没过，还是 HTTP 返回了 5xx？
- 是服务端慢，还是下游数据库慢？

把黑盒拆成六段，每一段都有对应的命令和现象。这大概就是从「会用」到「能修」的第一步。

你第一次遇到「服务启动了但连不上」是什么原因？欢迎在评论区聊聊，我会把典型问题整理成下一篇。

**下一篇：《为什么高并发不能靠加线程：从阻塞 IO 到 epoll》**

---

## 发布前检查

- [ ] 把 6 张图做好，正文中的 ASCII 图和表格替换为图片（公众号移动端表格会挤）
- [ ] 本机与公网两条 `curl -w` 数据重新跑一遍，确认数字仍可复现
- [ ] 仓库链接、公众号名片、历史文章链接补上
- [ ] 「PageHub」项目名和仓库地址确认是否公开
- [ ] 结尾互动问题保留，发布后 1 小时内回复评论
- [ ] 同步拆两条小红书：
  - 《三次握手为什么不是两次？用一张图讲清》
  - 《HTTPS 到底加密了什么？》

## 事实与口径备注（不发布）

1. 公网 `example.com` 的 TLS 1.26s 明显偏慢，可能和本机网络 / 代理有关，正文里按「这条数据的结论」写，不外推成「TLS 普遍要 1 秒」。
2. `TIME_WAIT` 是 2MSL，Linux 上通常 60 秒；正文没写具体秒数，避免平台差异。
3. TLS 1.3 的 0-RTT 会话复用有重放风险，正文只提「可到 0 RTT」，没展开。
4. 「第三次握手可以携带数据」这个细节没写，避免篇幅失控；评论区有人问可以补。
5. `python -m http.server` 的宽容行为已在正文标注，防止读者把它当协议标准。
