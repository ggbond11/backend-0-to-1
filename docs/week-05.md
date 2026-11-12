# W5：网络基础：一个请求的完整旅程

> 本周目标：从单机 CLI 走到网络世界，能解释「浏览器输入 URL 到页面出现」之间发生了什么。  
> 产物：`labs/week05-network/` 的 TCP Echo 实验 + `notes/curl-v-notes.md` + 一张请求生命周期时序图。  
> 起点：W4 的 CLI v1.0，已经会读写文件、处理并发、打 jar。  
> 本周不写 Spring、不碰数据库。先把 Socket、TCP、HTTP 报文摸清楚，W8 手写 HTTP Server 才不会变成照抄。

---

## 本周怎么用这份讲义

W5 的内容比前四周都多，不要试图一天读完。按「输入 → 动手 → 输出」拆成 5 天：

| 天 | 输入 | 动手 |
|---|---|---|
| 周一 | 分层模型、IP/端口/Socket、TCP vs UDP | `ping`、`nc`、`lsof`，确认本机端口 |
| 周二 | 三次握手、四次挥手、TIME_WAIT | 画握手/挥手图，抓一次 TCP 流 |
| 周三 | HTTP 报文、方法、状态码、Header | `curl -v` + `nc` 手写请求 |
| 周四 | HTTPS/TLS、证书链、DNS | `openssl s_client`、`dig` |
| 周五 | 全链路、`curl -w` 延迟拆解 | 写 TCP Echo Server/Client |
| 周六 | 整合 | 完成验收清单，补笔记 |
| 周日 | 输出 | 公众号 + 小红书提纲/成稿 |

如果本周只有 8 小时，走「最小路径」：

```text
第 1–4 节（网络基础）
  + 第 5 节（握手/挥手）
  + 第 6 节（HTTP 报文）
  + 第 10 节（TCP Echo）
  + 第 11 节（curl -v）
```

HTTPS 和 DNS 可以先理解概念，下周再补实验。

---

## 1. 为什么 W5 学网络

W1–W4 的程序都活在一个进程里：

```text
键盘 → PageHubCli → PostService → PostStorage → 文件
```

W5 开始，事情变成两个进程、甚至两台机器：

```text
浏览器 / curl  ──────网络──────→  服务端进程
     客户端                           PageHub
```

后面 PageHub 会长成这样：

```text
浏览器
  ↓ HTTPS
Nginx
  ↓ HTTP
Spring Boot（PageHub）
  ↓
MySQL / Redis
```

这条链路里，每一段都可能出问题：

- 域名解析失败；
- TCP 连不上；
- TLS 证书报错；
- HTTP 状态码不对；
- 服务端处理慢；
- 数据库查询慢。

本周先解决最前面的一段：**一个请求怎么从客户端走到服务端，再走回来。**

### 1.1 本周要回答的四个问题

| 问题 | 关键词 | 本周产物 |
|---|---|---|
| 域名怎么变成 IP？ | DNS | `dig` / `/etc/hosts` 实验 |
| 两台机器怎么建立可靠连接？ | TCP | 三次握手、四次挥手、TIME_WAIT |
| 请求和响应长什么样？ | HTTP | `curl -v`、`nc` 手写请求 |
| 传输过程怎么保密？ | HTTPS / TLS | 证书链、加密范围 |

### 1.2 本周不做什么

- 不背 OSI 七层的完整定义；
- 不手写 TLS；
- 不做完整 HTTP Server（W8 做）；
- 不学 Nginx 配置（W13 做）。

先把「协议在解决什么问题」讲清楚，再动手。

---

## 2. 分层模型：不要一上来背七层

### 2.1 OSI 七层 vs TCP/IP 四层

面试里常问 OSI 七层，但工程里更常用 TCP/IP 四层：

| TCP/IP 层 | 负责什么 | 典型协议 | 你熟悉的工具 |
|---|---|---|---|
| 应用层 | 数据长什么样、代表什么业务含义 | HTTP、DNS、SMTP、WebSocket | `curl`、浏览器、`dig` |
| 传输层 | 进程到进程的通信、可靠性 | TCP、UDP | `nc`、`ss`、`lsof` |
| 网络层 | 主机到主机的寻址和路由 | IP、ICMP | `ping`、`traceroute` |
| 链路层 | 同一局域网内的帧传输 | Ethernet、Wi-Fi、ARP | `arp`、`ifconfig` |

OSI 的「会话层 / 表示层」在 TCP/IP 里通常被应用层吸收。初学阶段不用纠结七层和四层的对应关系，重点是：

> **每一层只关心自己的头部，不关心上一层的数据内容。**

### 2.2 封装：HTTP 是怎么被装进 TCP 的

```text
应用层：  HTTP 请求（文本）
             ↓
传输层：  TCP 头 + HTTP 数据
             ↓
网络层：  IP 头 + TCP 段
             ↓
链路层：  以太网头 + IP 包 + 帧尾
```

接收端反过来一层层拆：

```text
链路层拆帧 → 网络层拆 IP → 传输层拆 TCP → 应用层拿到 HTTP 文本
```

所以：

- HTTP 不需要知道 IP 怎么路由；
- TCP 不需要知道 HTTP 是 GET 还是 POST；
- IP 不需要知道里面是网页还是数据库查询。

这就是分层的价值：**每层可以独立演进。**

### 2.3 工具对应到层

| 工具 | 主要观察哪一层 | 用途 |
|---|---|---|
| `ping` | 网络层（ICMP） | 主机是否可达、RTT |
| `traceroute` | 网络层 | 经过哪些路由器 |
| `nc` | 传输层 | 手动建立 TCP/UDP 连接，发原始字节 |
| `curl` | 应用层 | 发 HTTP 请求、看响应 |
| `dig` | 应用层（DNS） | 查域名解析 |
| `openssl s_client` | 传输层之上（TLS） | 看证书、握手过程 |
| `ss` / `lsof` | 传输层 | 看本机端口和连接状态 |

---

## 3. IP、端口与 Socket

### 3.1 IP 定位主机，端口定位进程

```text
127.0.0.1:9000
└── IP ──┘ └端口┘
  哪台机器   哪个进程
```

- IP 负责找到机器；
- 端口负责找到机器上的某个监听进程；
- 一个进程可以监听多个端口；
- 同一个端口同一时刻通常只能被一个进程监听（除非使用 SO_REUSEPORT 等机制）。

常见端口：

| 端口 | 服务 |
|---|---|
| 80 | HTTP |
| 443 | HTTPS |
| 3306 | MySQL |
| 6379 | Redis |
| 8080 | 常见开发端口 |
| 9000 | 本周 Echo Server |

### 3.2 Socket 四元组

一条 TCP 连接由四元组唯一标识：

```text
(源 IP, 源端口, 目标 IP, 目标端口)
```

例如：

```text
192.168.1.10:53124  →  127.0.0.1:9000
```

客户端端口通常是操作系统随机分配的临时端口。服务端监听 `9000`，但每条连接在服务端也会有一个独立的 socket。

查看本机连接：

```bash
# macOS
lsof -iTCP:9000 -sTCP:LISTEN
lsof -iTCP:9000

# Linux
ss -tanp | grep 9000
```

### 3.3 `127.0.0.1`、`0.0.0.0`、`localhost`

| 地址 | 含义 |
|---|---|
| `127.0.0.1` | 本机回环地址，只有本机能访问 |
| `0.0.0.0` | 监听所有网卡，局域网/公网可能都能访问 |
| `localhost` | 通常是 `127.0.0.1`，也可能解析成 IPv6 的 `::1` |

实验阶段建议服务端绑定 `127.0.0.1`，避免把未加防护的服务暴露到局域网。

如果服务端只绑定了 IPv4 的 `127.0.0.1`，而客户端用 `localhost` 解析到了 `::1`，就可能出现「明明启动了却连不上」。遇到这种情况，先显式用 `127.0.0.1` 排除变量。

---

## 4. TCP vs UDP

### 4.1 一张表看清区别

| 维度 | TCP | UDP |
|---|---|---|
| 连接 | 面向连接，先握手 | 无连接，直接发 |
| 可靠性 | 确认、重传、去重 | 不保证送达 |
| 顺序 | 保证字节顺序 | 不保证顺序 |
| 流量控制 | 有 | 无 |
| 拥塞控制 | 有 | 无（由应用自己处理） |
| 数据边界 | 字节流，没有消息边界 | 保留数据报边界 |
| 典型场景 | HTTP/1.1、HTTP/2、MySQL、Redis | DNS、视频、游戏、QUIC |

### 4.2 TCP 是字节流，不是消息流

这是后端新手最容易踩的坑之一。

TCP 只保证：

> 你发的字节，按顺序、可靠地到达对方。

它**不保证**：

- 一次 `write` 对应一次 `read`；
- 一次 `read` 只拿到一条消息；
- 消息之间自动有边界。

例如客户端连续发：

```text
hello\n
world\n
```

服务端可能一次读到：

```text
hello\nworld\n
```

也可能分两次读到：

```text
hel
lo\nworld\n
```

这就是所谓的「粘包 / 拆包」。它不是 TCP 的 bug，而是**应用层没有定义消息边界**。

### 4.3 怎么定义消息边界

常见三种方式：

| 方式 | 例子 | 优点 | 缺点 |
|---|---|---|---|
| 分隔符 | 每行以 `\n` 结尾 | 简单、可读 | 内容里不能随便出现分隔符 |
| 长度前缀 | 先发 4 字节长度，再发内容 | 二进制安全、效率高 | 实现稍复杂 |
| 固定长度 | 每个消息固定 100 字节 | 解析简单 | 不灵活、浪费空间 |

HTTP/1.1 用的是：

- 请求头 + 空行 + body；
- body 长度由 `Content-Length` 指定；
- 或者使用 `Transfer-Encoding: chunked`。

本周 Echo Server 用「换行符」做边界，所以客户端必须先发一行（带 `\n`），服务端的 `readLine()` 才会返回。

---

## 5. 三次握手与四次挥手

### 5.1 三次握手

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server

    C->>S: SYN, seq=x
    S-->>C: SYN + ACK, seq=y, ack=x+1
    C->>S: ACK, ack=y+1
    Note over C,S: 连接建立，可以开始传数据
```

用日常对话类比：

```text
客户端：你能听到我吗？（SYN）
服务端：能听到，你能听到我吗？（SYN + ACK）
客户端：能听到。（ACK）
```

### 5.2 为什么不是两次

两次只能确认：

- 客户端能发、服务端能收；
- 服务端能发、客户端能收（通过第二次的 SYN+ACK，客户端知道）。

但服务端还不知道：

> 客户端到底有没有收到我的 SYN+ACK？

第三次 ACK 让服务端确认「客户端收到了我的初始序列号」，双方都确认了彼此的发送和接收能力。

另一个重要原因：防止历史重复连接请求。网络中可能滞留一个旧的 SYN，如果只有两次握手，服务端可能为一个早已失效的连接建立资源；三次握手配合序列号可以过滤掉这种情况。

### 5.3 四次挥手

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server

    C->>S: FIN
    S-->>C: ACK
    Note over S: 服务端可能还有数据要发
    S->>C: FIN
    C-->>S: ACK
    Note over C,S: 连接关闭
```

### 5.4 为什么挥手是四次

TCP 是全双工的：两个方向的数据流独立关闭。

客户端说「我没有数据要发了」（FIN），但服务端可能还有数据没发完。所以服务端先 ACK：「知道了，但我还没发完」；等自己发完，再发 FIN。两个方向各关一次，加上两个 ACK，就是四次。

### 5.5 TIME_WAIT 是什么

主动关闭连接的一方，在发送最后一个 ACK 后会进入 `TIME_WAIT`，等待 `2MSL`（Maximum Segment Lifetime）。

它解决两个问题：

1. 如果最后一个 ACK 丢了，对方会重发 FIN，处于 `TIME_WAIT` 的一方还能再回一次 ACK；
2. 让旧连接的迟到报文在网络中消失，避免影响使用相同四元组的新连接。

查看：

```bash
# macOS / Linux
netstat -an | grep TIME_WAIT
ss -tan state time-wait
```

高并发短连接服务里，大量 `TIME_WAIT` 可能耗尽本地端口。解决方向不是「把 TIME_WAIT 调成 0」，而是：

- 使用连接池 / keep-alive，减少短连接；
- 合理调整内核参数；
- 从架构上减少频繁建连。

---

## 6. HTTP：跑在 TCP 上的请求-响应协议

### 6.1 HTTP 报文长什么样

HTTP/1.1 是文本协议。一个请求：

```http
GET /posts?page=1 HTTP/1.1
Host: pagehub.local
User-Agent: curl/8.7.1
Accept: application/json
Connection: close

```

一个响应：

```http
HTTP/1.1 200 OK
Content-Type: application/json; charset=utf-8
Content-Length: 42
Connection: close

{"items":[],"page":1,"total":0}
```

拆开看：

```text
请求行：  GET /posts?page=1 HTTP/1.1
请求头：  Host / User-Agent / Accept / Connection ...
空行：    告诉服务端「头结束了」
请求体：  GET 通常没有；POST/PUT 可能有
```

响应同理：

```text
状态行：  HTTP/1.1 200 OK
响应头：  Content-Type / Content-Length ...
空行：
响应体：  JSON / HTML / 图片字节
```

### 6.2 方法：GET、POST、PUT、PATCH、DELETE

| 方法 | 语义 | 安全 | 幂等 |
|---|---|---|---|
| GET | 获取资源 | 是 | 是 |
| HEAD | 只拿响应头 | 是 | 是 |
| POST | 创建资源 / 执行动作 | 否 | 通常否 |
| PUT | 整体替换资源 | 否 | 是 |
| PATCH | 局部修改资源 | 否 | 不一定 |
| DELETE | 删除资源 | 否 | 是 |

- **安全**：不改变服务端状态；
- **幂等**：执行一次和执行多次，最终状态一样。

为什么幂等重要：网络超时后客户端可能重试。如果 `POST /orders` 不幂等，重试可能创建两笔订单；`PUT /users/1` 重试通常安全。

### 6.3 状态码：先记大类，再记常用

| 大类 | 含义 | 常见 |
|---|---|---|
| 2xx | 成功 | 200 OK、201 Created、204 No Content |
| 3xx | 重定向 / 缓存 | 301、302、304 Not Modified |
| 4xx | 客户端错误 | 400、401、403、404、409、429 |
| 5xx | 服务端错误 | 500、502、503、504 |

几个容易混的：

- **301 Moved Permanently**：永久重定向，搜索引擎会更新地址；
- **302 Found**：临时重定向，地址以后可能变；
- **304 Not Modified**：缓存还有效，服务端不返回 body；
- **307 Temporary Redirect / 308 Permanent Redirect**：和 302/301 类似，但明确要求保留原请求方法（301/302 历史上可能把 POST 改成 GET）；
- **401 Unauthorized**：没认证，或者认证失效；
- **403 Forbidden**：认证了，但没权限；
- **404 Not Found**：资源不存在；
- **409 Conflict**：状态冲突，比如重复创建；
- **429 Too Many Requests**：限流；
- **502 Bad Gateway**：网关收到上游的无效响应；
- **503 Service Unavailable**：服务暂时不可用；
- **504 Gateway Timeout**：网关等上游超时。

### 6.4 常用请求头 / 响应头

| Header | 作用 |
|---|---|
| `Host` | 请求的目标域名（HTTP/1.1 必需） |
| `Content-Type` | body 的格式，如 `application/json` |
| `Content-Length` | body 的字节数 |
| `Accept` | 客户端能接受的响应类型 |
| `Authorization` | 认证信息，如 `Bearer <token>` |
| `Cookie` | 浏览器自动带上的 Cookie |
| `Set-Cookie` | 服务端让浏览器保存 Cookie |
| `Cache-Control` | 缓存策略 |
| `ETag` | 资源版本标识，用于缓存校验 |
| `Connection` | `keep-alive` 或 `close` |

### 6.5 HTTP/1.0、1.1、2、3

| 版本 | 关键变化 | 解决的问题 |
|---|---|---|
| HTTP/1.0 | 默认短连接 | 早期简单请求 |
| HTTP/1.1 | 默认 keep-alive、Host 头、chunked | 减少重复建连 |
| HTTP/2 | 二进制分帧、多路复用、头部压缩 | HTTP/1.1 的队头阻塞 |
| HTTP/3 | 基于 QUIC/UDP | TCP 层队头阻塞、握手延迟 |

注意：HTTP/2 的多路复用解决的是 **HTTP 层**的队头阻塞；底层仍然是 TCP，丢包时所有流都可能被阻塞。HTTP/3 换到 QUIC（基于 UDP），才进一步解决 TCP 层的问题。

### 6.6 HTTP 是无状态的

HTTP 本身不记得上一个请求是谁发的。每个请求都要自带足够的信息。

为了让服务端「记住」用户，常见方案：

- Cookie + Session：服务端存会话；
- Token / JWT：客户端每次带 token；
- OAuth2：授权流程。

这也是 W9 之后要做登录系统的基础。

---

## 7. HTTPS / TLS：到底加密了什么

### 7.1 HTTPS = HTTP + TLS

```text
HTTP 报文
   ↓
TLS 加密
   ↓
TCP
   ↓
IP
```

HTTPS 默认端口 443。它不是一个全新的应用协议，而是「HTTP 跑在 TLS 之上」。

### 7.2 TLS 握手简化版

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server

    C->>S: ClientHello（支持的版本、加密套件、SNI）
    S-->>C: ServerHello + 证书
    C->>S: 验证证书，生成/协商密钥
    C->>S: Finished（此后加密）
    S-->>C: Finished
    Note over C,S: 开始传输加密的 HTTP 数据
```

TLS 1.3 通常 1 个 RTT 完成握手；TLS 1.2 通常 2 个 RTT。会话复用可以进一步减少开销。

### 7.3 证书链

浏览器不直接信任「某个网站自己签的证书」，它信任的是一组根 CA。

```text
服务器证书
   ↑ 由
中间 CA 证书
   ↑ 由
根 CA 证书（预装在系统/浏览器信任库）
```

验证内容：

- 证书是否由受信任的 CA 签发；
- 域名是否匹配；
- 是否在有效期内；
- 证书链是否完整；
- 是否被吊销。

常见错误：

- 证书过期；
- 域名不匹配；
- 自签名证书；
- 中间证书缺失；
- 系统时间不对。

### 7.4 HTTPS 加密了什么，没加密什么

加密：

- HTTP 请求行、请求头、请求体；
- HTTP 响应行、响应头、响应体；
- 传输内容的完整性。

不完全隐藏：

- 你连接的服务器 IP；
- TLS 握手中的 SNI（某些情况下可被中间观察，ECH 可缓解）；
- 流量大小、时间、频率；
- DNS 查询（除非使用 DoH/DoT）。

所以「HTTPS 万能安全」是错的：它保护传输过程中的机密性和完整性，不保护被攻破的服务器，也不隐藏所有元数据。

### 7.5 动手看证书

```bash
openssl s_client -connect example.com:443 -servername example.com -showcerts </dev/null
```

重点看：

- `subject=`：证书签给谁；
- `issuer=`：谁签的；
- `Verify return code`：验证结果；
- 证书链里每一层的 `s:` / `i:`。

---

## 8. DNS：域名怎么变成 IP

### 8.1 为什么需要 DNS

人记不住 IP，机器不擅长记域名。DNS 就是互联网的电话簿：

```text
pagehub.com  →  203.0.113.10
```

### 8.2 递归查询 vs 迭代查询

你问本地 DNS 解析器：「pagehub.com 的 IP 是多少？」

本地解析器可能：

1. 先看缓存；
2. 没有缓存，去问根服务器；
3. 根服务器说「去问 `.com` 的 TLD 服务器」；
4. TLD 服务器说「去问这个域名的权威服务器」；
5. 权威服务器返回 IP；
6. 本地解析器把结果缓存起来，返回给你。

这是**递归查询**（你只问一次，解析器帮你跑完）。解析器访问根/TLD/权威服务器时，通常是**迭代查询**（每台服务器只告诉你下一步去问谁）。

DNS 查询通常走 UDP 53：一次请求一个包，快。响应太大放不下时，解析器会改用 TCP；区域传送（AXFR）也走 TCP。DoH（DNS over HTTPS）和 DoT（DNS over TLS）则是把 DNS 查询再包进 HTTPS/TLS。

### 8.3 常见记录类型

| 类型 | 作用 | 例子 |
|---|---|---|
| A | 域名 → IPv4 | `example.com → 93.184.216.34` |
| AAAA | 域名 → IPv6 | `example.com → 2606:...` |
| CNAME | 域名别名 | `www.example.com → example.com` |
| MX | 邮件服务器 | `example.com → mail.example.com` |
| TXT | 文本记录 | SPF、域名验证 |
| NS | 权威 DNS 服务器 | `example.com → ns1.example.com` |

### 8.4 TTL 与缓存

DNS 记录有 TTL（Time To Live）。解析器会缓存 TTL 秒。

这带来一个常见现象：

> 你改了 DNS，但有的用户已经生效，有的用户还没生效。

不是「DNS 坏了」，而是不同层级的缓存还没过期。上线切换域名时要考虑 TTL。

### 8.5 常用命令

```bash
# 查 A 记录
dig example.com A

# 查完整解析过程
dig +trace example.com

# 指定 DNS 服务器
dig @8.8.8.8 example.com

# 看本机 hosts
cat /etc/hosts
```

`/etc/hosts` 的优先级通常高于 DNS，本地开发常用它把域名指到 `127.0.0.1`：

```text
127.0.0.1 pagehub.local
```

---

## 9. 一个请求的完整旅程

把前面的知识串起来：

```mermaid
sequenceDiagram
    participant B as Browser
    participant D as DNS
    participant S as Server
    participant A as App
    participant DB as Database

    B->>D: pagehub.com 的 IP？
    D-->>B: 203.0.113.10
    B->>S: TCP SYN
    S-->>B: SYN + ACK
    B->>S: ACK
    B->>S: TLS ClientHello
    S-->>B: 证书 + ServerHello
    B->>S: 加密的 HTTP GET /feed
    S->>A: 转发请求
    A->>DB: SELECT ...
    DB-->>A: 结果
    A-->>S: JSON
    S-->>B: HTTP 200 + JSON
    B->>B: 解析 JSON，渲染页面
```

### 9.1 延迟都花在哪

一次 HTTPS 请求的粗略 RTT 预算：

```text
DNS：0 ~ 几十 ms（有缓存则接近 0）
TCP 握手：1 RTT
TLS 握手：1~2 RTT
HTTP 请求/响应：1 RTT + 服务端处理时间
```

所以：

- 首屏慢，可能是 DNS、TCP、TLS、服务端、数据库中的任意一段；
- 有了连接复用，后续请求省掉 TCP/TLS 握手；
- CDN 把静态资源放到离用户更近的地方，减少 RTT；
- 服务端慢，不一定是网络慢，可能是数据库慢。

### 9.2 用 curl 量化每一段

```bash
curl -o /dev/null -s \
  -w 'dns=%{time_namelookup}s tcp=%{time_connect}s tls=%{time_appconnect}s ttfb=%{time_starttransfer}s total=%{time_total}s\n' \
  https://example.com
```

| 字段 | 含义 |
|---|---|
| `time_namelookup` | DNS 解析耗时 |
| `time_connect` | TCP 连接建立耗时 |
| `time_appconnect` | TLS 握手完成耗时 |
| `time_starttransfer` | 首字节到达耗时（TTFB） |
| `time_total` | 整个请求耗时 |

如果 `time_namelookup` 很大，先查 DNS；如果 `time_connect` 大，查网络/防火墙；如果 `time_appconnect` 大，查 TLS；如果 `ttfb` 大，查服务端处理。

---

## 10. 动手实验 1：TCP Echo Server

### 10.1 目标

写一个最简单的 Echo 服务：

```text
客户端发送：ping
服务端返回：echo: ping
```

它不涉及 HTTP，只验证你对 Socket、阻塞 IO、线程的基本理解。

### 10.2 目录

```text
labs/week05-network/
├── src/
│   ├── TcpEchoServer.java
│   └── TcpEchoClient.java
├── notes/
│   └── curl-v-notes.md
└── README.md
```

### 10.3 服务端最小版本

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class TcpEchoServer {

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 9000;

        try (ServerSocket server = new ServerSocket(
                port, 50, InetAddress.getByName("127.0.0.1"))) {

            System.out.println("Echo Server listening on 127.0.0.1:" + port);

            while (true) {
                Socket socket = server.accept();
                System.out.println("client connected: " + socket.getRemoteSocketAddress());

                // 一个连接一个线程：先跑通，再考虑线程池
                new Thread(() -> handle(socket), "client-" + socket.getPort()).start();
            }
        }
    }

    private static void handle(Socket socket) {
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("recv: " + line);
                out.println("echo: " + line);
            }
        } catch (IOException e) {
            System.err.println("client error: " + e.getMessage());
        }
    }
}
```

### 10.4 客户端最小版本

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class TcpEchoClient {

    public static void main(String[] args) throws IOException {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 9000;

        try (Socket socket = new Socket(host, port);
             BufferedReader stdin = new BufferedReader(new InputStreamReader(
                     System.in, StandardCharsets.UTF_8));
             BufferedReader in = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

            String line;
            while ((line = stdin.readLine()) != null) {
                out.println(line);          // println 会补 \n，服务端 readLine 才能返回
                String response = in.readLine();
                if (response == null) {
                    break;
                }
                System.out.println(response);
            }
        }
    }
}
```

### 10.5 运行

```bash
cd outputs/pagehub/labs/week05-network
source ../../scripts/java-env.sh

mkdir -p out
javac -encoding UTF-8 -d out src/*.java

# 终端 1
java -cp out TcpEchoServer 9000

# 终端 2
java -cp out TcpEchoClient 127.0.0.1 9000
```

在客户端输入：

```text
ping
```

看到：

```text
echo: ping
```

再开一个客户端，确认两个连接可以同时工作。

### 10.6 这个实验在教什么

- `ServerSocket` 负责监听，`accept()` 阻塞等待连接；
- `new ServerSocket(port, 50, ...)` 里的 `50` 是 backlog：已经完成握手、但还没被 `accept()` 取走的连接队列长度；
- `Socket` 代表一条连接；
- `getInputStream()` / `getOutputStream()` 是字节流；
- `BufferedReader.readLine()` 以换行符作为消息边界；
- `PrintWriter(..., true)` 的 `true` 表示自动 flush，但只对 `println` / `printf` 等有效；
- 一个连接一个线程能跑通，但线程数量不受控，生产环境要用线程池或 NIO。

### 10.7 可以继续改的地方

- 把 `new Thread` 换成 `ExecutorService`，限制最大并发；
- 给 `Socket` 设置 `setSoTimeout(5000)`，避免客户端不发言导致线程永久阻塞；
- 把「换行分隔」改成「4 字节长度前缀 + 内容」，理解二进制协议；
- 增加命令：`/quit` 关闭连接；
- 记录当前连接数，观察线程和连接的关系。

---

## 11. 动手实验 2：用 curl 和 nc 看 HTTP

### 11.1 起一个本地 HTTP 服务

```bash
cd /tmp
python3 -m http.server 8000
```

它会以当前目录为根，提供静态文件服务。

### 11.2 `curl -v` 逐行读

另一个终端：

```bash
curl -v http://127.0.0.1:8000/
```

你会看到类似：

```text
*   Trying 127.0.0.1:8000...
* Connected to 127.0.0.1 (127.0.0.1) port 8000
> GET / HTTP/1.1
> Host: 127.0.0.1:8000
> User-Agent: curl/8.x
> Accept: */*
>
< HTTP/1.0 200 OK
< Server: SimpleHTTP/0.6 Python/3.x
< Content-type: text/html
< Content-Length: ...
<
<!DOCTYPE HTML>
...
```

对照解释：

| 输出 | 含义 |
|---|---|
| `Connected to ...` | TCP 连接建立成功 |
| `>` 开头 | 客户端发出的请求 |
| `GET / HTTP/1.1` | 请求行：方法、路径、版本 |
| `Host:` | 目标主机 |
| 空行 | 请求头结束 |
| `<` 开头 | 服务端返回的响应 |
| `HTTP/1.0 200 OK` | 状态行 |
| `Content-type` / `Content-Length` | 响应头 |
| 空行后的 HTML | 响应体 |

### 11.3 用 `nc` 手写请求

```bash
printf 'GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n' | nc 127.0.0.1 8000
```

注意：

- `\r\n` 是 HTTP 规定的换行；
- 最后必须有一个空行（连续两个 `\r\n`）；
- `Connection: close` 让服务端在响应后关闭连接，`nc` 不会一直等；
- 如果 `nc` 一直不退出，可以加超时参数，或手动 Ctrl-C。

### 11.4 观察状态码

```bash
curl -i http://127.0.0.1:8000/not-exist
curl -I http://127.0.0.1:8000/
```

- 第一个应该看到 `404 Not Found`；
- 第二个只拿响应头（HEAD 请求）。

### 11.5 记录到 notes

在 `notes/curl-v-notes.md` 里至少写：

```markdown
# curl -v 观察记录

## 请求
- 请求行：
- Host：
- 其他请求头：
- 是否有请求体：

## 响应
- 状态行：
- Content-Type：
- Content-Length：
- 响应体前 3 行：

## 我的解释
- 哪一步是 TCP 连接：
- 哪一步是 HTTP 请求：
- 空行的作用：
```

---

## 12. 动手实验 3：画请求生命周期图

在 `docs/network-request-lifecycle.md` 里画一张图，至少包含：

```text
DNS 解析
  → TCP 三次握手
  → TLS 握手（HTTPS）
  → HTTP 请求
  → 服务端处理
  → HTTP 响应
  → 连接复用或关闭
```

要求：

- 标出每一步大概消耗几个 RTT；
- 标出哪些步骤可以缓存；
- 标出哪些步骤可能失败，失败时用户看到什么；
- 最后写一段「如果页面打不开，我会按什么顺序排查」。

排查顺序建议：

```text
1. DNS 能不能解析？
2. TCP 端口通不通？
3. TLS 证书有没有问题？
4. HTTP 状态码是多少？
5. 服务端日志有没有请求？
6. 数据库/下游是否慢？
```

---

## 13. W5 验收标准

### 功能

- [x] `TcpEchoServer` 能启动并监听 `127.0.0.1:9000`。
- [x] `TcpEchoClient` 能连接、发送一行、收到回显（本实验为原样回显，讲义示例是 `echo: ...`）。
- [x] 两个客户端可以同时连接，互不影响。
- [x] 客户端关闭后，服务端线程能结束，不残留大量线程。

### HTTP 观察

- [ ] 能用 `curl -v` 解释请求行、请求头、空行、响应行、响应头、响应体。
- [ ] 能用 `nc` 手写一个 HTTP/1.1 请求并拿到响应。
- [ ] 能说出 200、301、304、400、401、403、404、500、502、504 的含义。
- [ ] 能解释 `Content-Length` 和 `Connection: close` 的作用。

### 网络原理

- [ ] 能画出三次握手和四次挥手。
- [ ] 能解释为什么握手是三次、挥手是四次。
- [ ] 能解释 TIME_WAIT 的作用和它带来的端口压力。
- [ ] 能解释 TCP 字节流为什么需要应用层消息边界。
- [ ] 能解释 HTTPS 加密了什么、没加密什么。
- [ ] 能解释 DNS 递归查询和迭代查询的区别。

### 交付物

- [x] `labs/week05-network/src/TcpEchoServer.java`
- [x] `labs/week05-network/src/TcpEchoClient.java`
- [x] `labs/week05-network/notes/curl-v-notes.md`
- [x] `docs/network-request-lifecycle.md`
- [ ] 一篇公众号草稿 + 两篇小红书草稿（可以先列提纲）

---

## 14. 常见坑

1. **以为 TCP 有消息边界**  
   `read()` 读到多少字节就是多少字节，业务消息要自己定边界。

2. **`PrintWriter` 忘记 autoFlush**  
   `new PrintWriter(out)` 默认不自动 flush，客户端可能一直等不到数据。用 `new PrintWriter(out, true)`，并注意它主要对 `println` 生效。

3. **客户端不发换行**  
   服务端用 `readLine()`，客户端必须发 `\n`，否则服务端一直阻塞。

4. **服务端绑定 `0.0.0.0` 后暴露到局域网**  
   实验阶段绑定 `127.0.0.1`，不要把一个没有认证的 Echo 服务开到公网。

5. **`localhost` 解析到 IPv6**  
   服务端只监听 IPv4 时，客户端用 `127.0.0.1` 更可控。

6. **一个连接一个线程，线程数失控**  
   少量连接没事；连接多了要线程池或 NIO。W6 会讲 IO 模型。

7. **看到大量 TIME_WAIT 就慌**  
   TIME_WAIT 是正常状态，不是 bug。先看连接模式，再谈内核参数。

8. **把 HTTP 状态码和业务错误码混在一起**  
   HTTP 状态码表达「这次 HTTP 请求的结果」；业务错误码表达「业务规则的结果」。两者可以配合，但不要用 200 包所有错误。

9. **HTTPS 证书报错时只看浏览器**  
   用 `openssl s_client` 看证书链和验证结果，比猜快。

10. **DNS 改了但没生效**  
    先看 TTL 和缓存，不要立刻怀疑服务器。

---

## 15. 内容选题

### 小红书 1：《三次握手为什么不是两次？用一张图讲清》

结构：

1. 两次握手看似够了，但服务端不知道客户端有没有收到自己的 SYN+ACK；
2. 三次握手确认双方收发能力，并过滤历史重复连接；
3. 用「你能听到我吗 / 能听到，你能听到我吗 / 能听到」类比；
4. 结尾放一张时序图。

### 小红书 2：《HTTPS 到底加密了什么？》

结构：

1. HTTPS = HTTP + TLS，不是新协议；
2. TLS 握手 + 证书链；
3. 加密 HTTP 内容，但不隐藏 IP、SNI、流量大小；
4. 用 `openssl s_client` 截一张证书链图。

### 公众号：《从输入 URL 到页面出现：一个请求的完整旅程》

结构：

1. URL 解析；
2. DNS；
3. TCP 三次握手；
4. TLS 握手；
5. HTTP 请求/响应；
6. 服务端和数据库；
7. 延迟排查：`curl -w` 五个时间字段；
8. 回到 PageHub：这套链路以后怎么用。

---

## 16. 面试延伸

- TCP 和 UDP 的区别？为什么视频用 UDP，HTTP 用 TCP？
- 三次握手为什么不是两次？四次挥手为什么不是三次？
- TIME_WAIT 过多怎么排查？为什么不能简单调成 0？
- TCP 粘包/拆包的本质是什么？HTTP 怎么解决？
- GET 和 POST 的区别？幂等性是什么？
- 301 和 302 的区别？304 有什么用？
- HTTP/1.1、HTTP/2、HTTP/3 的关键区别？
- HTTPS 握手过程？证书链如何验证？
- HTTPS 能防止中间人攻击吗？前提是什么？
- DNS 递归查询和迭代查询的区别？TTL 有什么用？
- 浏览器输入 URL 后，完整发生了什么？
- 如果页面打不开，你会按什么顺序排查？

答题时不要只背名词，尽量落到：

```text
它解决什么问题
没有它会怎样
代价是什么
在 PageHub 的哪一段会用到
```

---

## 17. 连接下一周

W5 的 Echo Server 只是「能收发字节」。

W8 要把它推进成：

```text
TCP Server
  → 读取 HTTP 请求行
  → 解析请求头
  → 路由到 /feed
  → 读取 PostService
  → 返回 HTTP 响应
  → 浏览器能访问的只读 Feed
```

所以本周的验收不是「代码多复杂」，而是：

> 你能不能在看到 `curl -v` 的输出时，准确说出每一行属于哪一层、下一步该查什么。

把这个问题回答清楚，W6 的操作系统/IO 模型、W8 的 HTTP Server 都会顺很多。
