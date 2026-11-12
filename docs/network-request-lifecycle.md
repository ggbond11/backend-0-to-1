# 一个请求的完整旅程

> 目标：能在白板上把这张图讲完，并说清每一步花几个 RTT、能不能缓存、失败时用户看到什么。
> 对应讲义：`docs/week-05.md` 第 9 节（全链路）、第 5 节（握手/挥手）。

## 1. 全景

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant R as DNS 解析器
    participant S as 服务端（Nginx/Spring）
    participant A as 应用逻辑
    participant DB as 数据库 / 缓存

    B->>R: pagehub.com 的 IP？
    R-->>B: 203.0.113.10（并缓存 TTL）
    Note over B,S: TCP 三次握手
    B->>S: SYN
    S-->>B: SYN + ACK
    B->>S: ACK
    Note over B,S: TLS 握手（HTTPS 才有）
    B->>S: ClientHello（版本、套件、SNI）
    S-->>B: ServerHello + 证书链
    B->>B: 验证证书、协商密钥
    B->>S: Finished（之后全部加密）
    S-->>B: Finished
    B->>S: HTTP 请求（加密的字节）
    S->>A: 路由到 /feed
    A->>DB: SELECT ...
    DB-->>A: 结果集
    A-->>S: JSON
    S-->>B: HTTP 200 + JSON
    Note over B,S: 连接复用（keep-alive）或四次挥手关闭
```

一句话版本：

```text
DNS → TCP → TLS → HTTP 请求 → 服务端处理 → HTTP 响应 → 复用或关闭
```

## 2. 每一步花多少、能不能缓存

| 步骤 | 典型耗时 | 能否缓存 | 失败时用户看到 | 先查什么 |
|---|---|---|---|---|
| DNS 解析 | 0 ~ 几十 ms，有缓存≈0 | 能（浏览器 / 系统 / 本地解析器，受 TTL 限制） | 「找不到服务器」「DNS_PROBE_FINISHED_NXDOMAIN」 | `dig`、`curl -v` 的 resolved 行 |
| TCP 握手 | 1 RTT | 能（连接池 / keep-alive 复用后为 0） | 一直转圈后超时，或「连接被拒绝」 | `nc -vz host 443`、`lsof` |
| TLS 握手 | 1 RTT（TLS 1.3）～2 RTT（1.2），会话复用可到 0 RTT | 能（会话票据 / TLS session resumption） | 证书警告页、`SSL_ERROR`、`curl: (60)` | `openssl s_client` 看 `Verify return code` |
| HTTP 请求 | 1 个上行包，通常可忽略 | 不能 | — | — |
| 服务端处理 | 微秒 ~ 秒级，取决于业务和下游 | 能（页面缓存 / 接口缓存） | 502 / 504 / 500 | 服务端日志、`curl -w` 的 ttfb |
| HTTP 响应 | 1 RTT + 传输时间 | 能（`Cache-Control` / `ETag` / CDN） | 慢、白屏、部分内容 | 看 `Content-Length` 与实际收到的字节 |
| 四次挥手 | 1~2 RTT（可异步，用户几乎无感） | — | 一般无感；短连接过多会耗尽本地端口 | `netstat \| grep TIME_WAIT` |

RTT 预算（首次访问一个 HTTPS 页面，粗略）：

```text
DNS        0 ~ 1 次往返（常被缓存，视为 0）
TCP        1 RTT
TLS        1 ~ 2 RTT
HTTP       1 RTT + 服务端处理时间
-----------------------------
合计       3 ~ 4 RTT 才开始收数据
```

第二次访问同一个站点，TCP 和 TLS 都能复用，就只剩 `1 RTT + 处理时间`。
这就是「首屏慢，刷新快」最朴素的原因。

## 3. 两条真实数据

用 `curl -w` 把每段拆开（字段含义见讲义 9.2）：

```bash
FMT='dns=%{time_namelookup}s tcp=%{time_connect}s tls=%{time_appconnect}s \
ttfb=%{time_starttransfer}s total=%{time_total}s code=%{http_code} size=%{size_download}B\n'
curl -o /dev/null -s -w "$FMT" http://localhost:8000/
curl -o /dev/null -s -w "$FMT" https://example.com
```

本机 HTTP（`python3 -m http.server`）：

```text
dns=0.000007s tcp=0.000207s tls=0.000000s ttfb=0.001999s total=0.002030s code=200 size=5311B
```

公网 HTTPS（`https://example.com`）：

```text
dns=0.079628s tcp=0.235026s tls=1.499287s ttfb=1.814339s total=1.814568s code=200 size=577B
```

怎么读这两行：

- 本机全是 0：`tls=0` 是因为压根没走 TLS；`total` 几乎就是服务端处理时间。
- 公网那行 `tls - tcp = 1.26s`，占了总耗时 1.81s 的七成：**问题在 TLS 握手，不在 DNS、也不在服务端**。
  这时去看 `openssl s_client`、看证书链、看是否走了代理，而不是去查数据库。
- `ttfb - tls = 0.31s` 才是「请求发出去到首字节回来」的部分，里面含服务端处理。

注意这些字段是**累计时间点**，不是区间：`time_connect` 已经包含 DNS，`time_appconnect` 包含前面两段。
真正的单段耗时要做减法。

## 4. 连接怎么收尾：keep-alive 还是四次挥手

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant S as 服务端
    Note over B,S: 复用（HTTP/1.1 默认 keep-alive）
    B->>S: 请求 1
    S-->>B: 响应 1
    B->>S: 请求 2（同一个连接，省掉 TCP/TLS 握手）
    S-->>B: 响应 2
    Note over B,S: 关闭（任一方主动）
    B->>S: FIN
    S-->>B: ACK
    Note over S: 服务端可能还有数据要发
    S->>B: FIN
    B-->>S: ACK
    Note over B: 主动关闭方进入 TIME_WAIT（2MSL）
```

要点：

- **全双工**，两个方向各自关闭，所以是四次而不是三次。
- 主动关闭的一方进 `TIME_WAIT`：给丢掉的最后一个 ACK 留重发机会，也让旧连接的迟到报文消失。
- 高并发短连接会出现大量 `TIME_WAIT`，正解是连接池 / keep-alive，不是把 `TIME_WAIT` 调成 0。
- HTTP/1.0 默认短连接（所以 `python -m http.server` 每次都关）；HTTP/1.1 默认 keep-alive。

## 5. 放进 PageHub 的语境

现在：

```text
PageHubCli ──→ PostService ──→ PostStorage ──→ posts.db
（一个进程，没有网络）
```

W8 之后：

```text
浏览器
  ↓ HTTPS（TLS 1.3）
Nginx            ← W13
  ↓ HTTP
Spring Boot      ← W10
  ↓
MySQL / Redis    ← W9
```

对应关系：

| 旅程里的步骤 | PageHub 里谁会用到 |
|---|---|
| DNS | 上线域名时配 A/CNAME 记录，切域名要看 TTL |
| TCP | 连接池（HikariCP）、Nginx 的 `keepalive` |
| TLS | 证书续期、把 HTTP 强制跳 HTTPS |
| HTTP 报文 | 接口设计：方法、状态码、`Content-Type`、`Content-Length` |
| 服务端处理 | Controller → Service → Repository |
| 缓冲 / 缓存 | `ETag`、`Cache-Control`、Redis |

W8 要手写的 HTTP Server，就是把这张图里从「HTTP 请求」到「HTTP 响应」那一段自己实现一遍，
前面三段（DNS/TCP/TLS）交给操作系统和 JDK。

## 6. 页面打不开时的排查顺序

```text
1. DNS 能不能解析？      dig example.com +short；curl -v 有没有 "resolved"
2. TCP 端口通不通？      curl -v 看 Trying/Connected；refused=没人监听，timeout=网络/防火墙
3. TLS 证书有没有问题？   openssl s_client -connect host:443 -servername host，看 Verify return code
4. HTTP 状态码是多少？   curl -i；4xx 查请求，5xx 查服务端
5. 服务端日志有没有请求？ 有请求 = 网络层 OK，问题在应用内部
6. 下游 / 数据库是否慢？  curl -w 拆 ttfb 与 total；看慢查询日志
```

对应「用户看到什么」：

| 卡在哪 | 用户看到 |
|---|---|
| DNS 失败 | 「找不到服务器」 |
| TCP 被拒 | 「连接被拒绝」（本地服务没起最常见） |
| TCP 超时 | 长时间转圈后超时（防火墙丢包 / 安全组） |
| TLS 失败 | 整个页面的证书警告，或接口直接报错 |
| 4xx | 页面正常但提示没权限 / 不存在 |
| 5xx | 错误页 / JSON `{"error":...}` |
| 服务端慢 | 白屏转圈，最终可能 504 |

## 7. 口述版（60 秒）

> 输入 URL 后，浏览器先查 DNS 拿到 IP，这一步可能命中缓存几乎不耗时；
> 然后和服务器做 TCP 三次握手，确认双方收发能力并同步序列号；
> 如果是 HTTPS，再做 TLS 握手，验证证书链、协商出会话密钥，之后所有 HTTP 内容都在加密通道里；
> 接着发出 HTTP 请求，请求行加请求头，加一个空行分隔，有 body 就接在后面；
> 服务端收到后路由到业务代码，查数据库或缓存，拼出响应，状态行加响应头加空行加 body 原路返回；
> 最后根据 keep-alive 决定复用连接还是四次挥手关闭，主动关闭方会进入 TIME_WAIT。
> 排查时按 DNS → TCP → TLS → HTTP 状态码 → 服务端日志 → 下游的顺序逐段确认，用 `curl -w` 的五个时间字段定位是哪一段慢。

## 8. 还没验证的部分

- [ ] 用 `tcpdump -i lo0 port 8000` 抓一次本地请求，把 SYN/SYN-ACK/ACK 和 `curl -v` 的行对上
- [ ] 用 `openssl s_client` 打印一次真实证书链（`Verify return code: 0 (ok)`）
- [ ] 同一站点连续两次 `curl -w`，观察 keep-alive 下第二次的 `time_connect` 是否接近 0
- [ ] 观察 `netstat -an | grep TIME_WAIT` 在反复短连接下的增长
