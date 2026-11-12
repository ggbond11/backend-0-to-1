# curl -v 观察记录

环境：macOS + `curl 8.7.1`，服务端是 `python3 -m http.server 8000`（Python 3.9.6 自带 `SimpleHTTP/0.6`），
文档根目录为 `/tmp`，请求的是目录列表页。

## 1. 原始输出

```bash
cd /tmp
python3 -m http.server 8000     # 终端 1
curl -v http://localhost:8000/  # 终端 2
```

```text
* Host localhost:8000 was resolved.
* IPv6: ::1
* IPv4: 127.0.0.1
  0     0    0     0    0     0      0      0 --:--:-- --:--:-- --:--:--     0
*   Trying [::1]:8000...
* Connected to localhost (::1) port 8000
> GET / HTTP/1.1
> Host: localhost:8000
> User-Agent: curl/8.7.1
> Accept: */*
>
* Request completely sent off
* HTTP 1.0, assume close after body
< HTTP/1.0 200 OK
< Server: SimpleHTTP/0.6 Python/3.9.6
< Date: Thu, 12 Nov 2026 09:41:31 GMT
< Content-type: text/html; charset=utf-8
< Content-Length: 5262
<
{ [5262 bytes data]
100  5262  100  5262    0     0  1671k      0 --:--:-- --:--:-- --:--:-- 1712k
* Closing connection
```

> 进度条那几行是 `curl` 的 stderr 统计，跟报文无关；`-s` 可以关掉，但 `-s` 同时会吃掉 `*` 那类提示，观察时不要加。

## 2. 逐行对照

| 输出 | 是什么 | 属于哪一层 |
|---|---|---|
| `* Host localhost:8000 was resolved.` / `* IPv6: ::1` / `* IPv4: 127.0.0.1` | 域名解析结果，先是 DNS | 应用层（DNS），走 UDP 53 |
| `*   Trying [::1]:8000...` | 发起 TCP 连接（SYN 出去了） | 传输层 |
| `* Connected to localhost (::1) port 8000` | 三次握手完成，连接建立 | 传输层 |
| `> GET / HTTP/1.1` | **请求行**：方法 + 路径 + 版本 | 应用层（HTTP） |
| `> Host: localhost:8000` | 请求头：目标主机（HTTP/1.1 必需） | 应用层 |
| `> User-Agent: curl/8.7.1` | 请求头：客户端标识 | 应用层 |
| `> Accept: */*` | 请求头：能接受什么类型 | 应用层 |
| `>` | **空行**：请求头结束，后面如果有 body 才是 body | 应用层 |
| `* Request completely sent off` | curl 侧提示，请求字节已全部写出 | — |
| `* HTTP 1.0, assume close after body` | curl 的判断：响应是 HTTP/1.0，没声明 keep-alive，读完 body 就当连接关闭 | 应用层 |
| `< HTTP/1.0 200 OK` | **状态行**：版本 + 状态码 + 原因短语 | 应用层 |
| `< Server: SimpleHTTP/0.6 Python/3.9.6` | 响应头：服务端软件 | 应用层 |
| `< Date: ...` | 响应头：服务端时间（GMT） | 应用层 |
| `< Content-type: text/html; charset=utf-8` | 响应头：body 的类型和编码 | 应用层 |
| `< Content-Length: 5262` | 响应头：body 的字节数 | 应用层 |
| `<` | **空行**：响应头结束 | 应用层 |
| `{ [5262 bytes data]` + HTML | **响应体**，和 `Content-Length` 的 5262 对得上 | 应用层 |
| `* Closing connection` | 短连接用完就关（之后是四次挥手） | 传输层 |

`<` 是服务端发来的，`>` 是客户端发出去的，`*` 是 curl 自己的注释——三者不要混着理解。

## 3. 三个问题

**哪一步是 TCP 连接？**
`Trying` 到 `Connected` 之间。`Trying` 表示 SYN 已发出，`Connected` 表示收到了 SYN+ACK 并回了 ACK，三次握手完成。
这一步失败的话，后面的 `>` 一行都不会出现——TCP 通不了，HTTP 无从谈起。

**哪一步是 HTTP 请求？**
`> GET / HTTP/1.1` 开始到空行结束（有 body 就再加上 body）。它们是 TCP 连接建立**之后**写进 socket 的普通文本字节。
所以 HTTP 本身不负责「怎么连上」，只负责「连上以后说什么」。

**空行的作用？**
分隔头部和正文。HTTP 没有长度前缀，只能靠「连续两个 CRLF」告诉对端「头到此为止，剩下的都是 body」。
少了这个空行，服务端会一直等头部继续传，表现为请求卡住直到超时。

## 4. 顺带观察到的几件事

### 4.1 `localhost` 走到了 IPv6

`curl -v http://localhost:8000/` 里是 `Trying [::1]:8000`，用 `curl -sv http://127.0.0.1:8000/` 才变成 `Trying 127.0.0.1:8000`。
这正是讲义 3.3/14.5 说的坑：服务端只监听 IPv4 时，客户端用 `localhost` 解析成 `::1` 就会「明明启动了却连不上」。
本次 python 服务端监听的是 `*:8000`（IPv6 通吃），所以两种都通。

### 4.2 200 和 404 的响应头不一样

```bash
curl -s -i http://localhost:8000/not-exist | head -8
```

```text
HTTP/1.0 404 File not found
Server: SimpleHTTP/0.6 Python/3.9.6
Date: Thu, 12 Nov 2026 09:41:37 GMT
Connection: close
Content-Type: text/html;charset=utf-8
Content-Length: 469
```

200 的响应里没有 `Connection`，404 反而多了一个 `Connection: close`。
原因是 HTTP/1.0 默认就是短连接，200 那条靠版本默认值即可；显式写出来只是让语义更清楚。
`Content-Length: 469` 依然有——**4xx 也有 body**，所以状态码和 body 是两件事。

### 4.3 `curl -I` 是 HEAD，只要头

```bash
curl -s -I http://localhost:8000/
```

```text
HTTP/1.0 200 OK
Server: SimpleHTTP/0.6 Python/3.9.6
Date: Thu, 12 Nov 2026 09:41:37 GMT
Content-type: text/html; charset=utf-8
Content-Length: 5262
```

没有 body，但 `Content-Length` 仍然是 5262：它的含义是「如果用 GET 拿，body 会有多少字节」。
这也是 HEAD 的用途——先问大小和类型，再决定要不要下载。

### 4.4 `Content-Length` 是字节数，不是字符数

`5262` 是 UTF-8 编码后的字节数。目录列表里有中文文件名时，字符数和字节数会对不上，
用字符数去算 `Content-Length` 是常见的自造协议 bug。

### 4.5 头字段名大小写不敏感

`SimpleHTTP` 回的是 `Content-type`（小写 t），规范里写的是 `Content-Type`。
HTTP 头名本来就不区分大小写，程序里比较时不要做大小写敏感的字符串比较。

## 5. 失败时是什么样

端口没人监听：

```text
*   Trying 127.0.0.1:8001...
* connect to 127.0.0.1 port 8001 from 127.0.0.1 port 63842 failed: Connection refused
* Failed to connect to 127.0.0.1 port 8001 after 0 ms: Couldn't connect to server
```

`Connection refused` 是**内核回的 RST**，说明 IP 通、包到了，只是那个端口没有进程在监听。
这和「超时」（包被防火墙丢了、或 IP 不通）是完全不同的两类问题：
前者查服务有没有起、端口对不对；后者查网络、防火墙、安全组。

## 6. 我的排查顺序（对应讲义 12 节）

```text
1. DNS 能不能解析？      → curl -v 有没有 resolved；dig 域名
2. TCP 端口通不通？      → Trying/Connected；refused 还是 timeout
3. TLS 证书有没有问题？   → https 时看 appconnect 和 Verify return code
4. HTTP 状态码是多少？    → 4xx 偏客户端，5xx 偏服务端
5. 服务端日志有没有请求？ → 有请求说明网络层 OK，问题在应用内部
6. 下游/数据库是否慢？    → curl -w 看 time_starttransfer 和 time_total 的差
```

## 7. nc 手写请求（任务 3）

### 7.1 原命令与真实输出

```bash
cd /tmp && python3 -m http.server 8000     # 终端 1
printf 'GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n' | nc localhost 8000
```

```text
HTTP/1.0 200 OK
Server: SimpleHTTP/0.6 Python/3.9.6
Date: Thu, 12 Nov 2026 09:44:05 GMT
Content-type: text/html; charset=utf-8
Content-Length: 5311

<!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
<html>
<head>
<meta http-equiv="Content-Type" content="text/html; charset=utf-8">
<title>Directory listing for /</title>
```

服务端日志同时出现一行，说明它是被当作正常 HTTP 请求解析的：

```text
::1 - - [12/Nov/2026 17:44:05] "GET / HTTP/1.1" 200 -
```

这段字节和 `curl -v` 里 `>` 开头的四行**完全等价**——curl 干的事就是把这些字节写进 socket。

### 7.2 每一段字节在干什么

| 发出去的字节 | 含义 |
|---|---|
| `GET / HTTP/1.1` + `\r\n` | 请求行：方法、路径、版本。HTTP 规定行结束是 CRLF，不是单独 `\n` |
| `Host: localhost` + `\r\n` | 请求头，HTTP/1.1 必需（一个 IP 上可能挂多个站点） |
| `Connection: close` + `\r\n` | 请求头：响应完就关连接，`nc` 才知道什么时候该退出 |
| `\r\n` | **空行**：头结束标志，也是最后一个请求头后面的那个 CRLF |
| （此处之后） | 请求体。GET 没有 body，所以直接结束 |

注意 `\r\n\r\n` 不是「两个换行」，而是「最后一行的 CRLF + 一个空的 CRLF」。
写脚本时少一个 `\r` 都可能在严格的服务器上被判 400。

### 7.3 为什么头结束必须有空行

因为 HTTP/1.1 是**文本协议，没有长度前缀**。服务端读请求时只能一行一行 `readLine()`：

```text
读请求行 → 读头，一行一个 → 遇到空行：头结束 → 按 Content-Length 读 body（没有就结束）
```

没有空行，服务端无法判断「下一行还是头，还是已经进入 body 了」，只能继续等。
报文里也没有别的结束标记，所以这个空行是**唯一的边界信号**。

两个反证实验：

**反证 1：缺空行、连接保持 → 服务端一直等**

```bash
( printf 'GET / HTTP/1.1\r\nHost: localhost\r\n'; sleep 4 ) | nc -w 2 localhost 8000
# 收到字节数=0
```

4 秒内一个字节都没回来，服务端日志里也**没有这条请求的记录**——它还在 `readLine()` 里等那个空行。

**反证 2：缺空行、但客户端关掉连接 → python 把 EOF 当成头结束**

```bash
printf 'GET / HTTP/1.1\r\nHost: localhost\r\n' | nc -w 3 localhost 8000
# HTTP/1.0 200 OK ...（居然回了 200）
```

这不是「空行可有可无」，而是 `SimpleHTTP` 的实现把读到的 EOF（`readLine()` 返回 `None`）也当头结束处理了。
严肃的服务器（nginx / Tomcat）遇到「头还没结束连接就断了」会返回 `400 Bad Request`。
用 python 的 `http.server` 做实验时要记得它有这个宽容行为，别拿它当标准。

### 7.4 有 body 时：空行之后才轮到 body

```bash
printf 'POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello' \
  | nc -w 3 localhost 8000
```

```text
HTTP/1.0 501 Unsupported method ('POST')
```

`http.server` 不支持 POST，所以回 501，但它确实把请求解析成了 POST 并读走了 5 字节 body：
日志里是 `"POST / HTTP/1.1" 501 -`。
这次 `Content-Length: 5` 就是 body 的长度依据——**空行负责「头在哪结束」，`Content-Length` 负责「body 有多长」**，两者配合才凑出完整报文。

### 7.5 顺手发现：`Host` 缺失 python 也不报错

```bash
printf 'GET / HTTP/1.1\r\nConnection: close\r\n\r\n' | nc -w 2 localhost 8000
# HTTP/1.0 200 OK
```

HTTP/1.1 规范要求必须有 `Host`，缺失应返回 400。`SimpleHTTP` 依然回了 200。
结论不变：**python 的 http.server 是观察报文的好玩具，不是校验规则的好参照。**

## 8. 还没做的

- `curl -w` 拆 DNS / TCP / TLS / TTFB 五段时间（讲义 9.2）：已实测，数据记在 `docs/network-request-lifecycle.md` 第 3 节
- 抓一次 TCP 流，把 `*` 提示和三次握手对齐（`sudo tcpdump -i lo0 port 8000`）
- 把请求改成不带 `Connection: close`，观察 `nc` 不退出（keep-alive 的表现）
