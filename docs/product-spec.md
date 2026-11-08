# 最终项目规格：页间 / PageHub

> 一个学习型内容社区。  
> 一句话：**让每个人把学到的东西，写成能被看见、被讨论、被收藏的页面。**

---

## 1. 项目定位

### 1.1 它是什么

一个面向学习者的轻量内容社区：

- 用户可以注册登录、发布图文笔记、打标签；
- 可以浏览关注流、最新流、热榜；
- 可以评论、点赞、收藏、关注作者；
- 作者会收到互动通知；
- 可以按标题、正文、标签搜索；
- 管理员可以下架违规内容、封禁用户。

### 1.2 为什么选这个项目

| 原因 | 说明 |
|---|---|
| 功能边界清晰 | 核心就是"内容 + 社交关系 + 通知"，不会无限膨胀 |
| 能长出后端知识点 | 缓存、MQ、Feed、搜索、限流、分布式锁都能自然接入 |
| 有真实用户流程 | 注册→发帖→互动→通知→搜索，面试时讲得完整 |
| 和内容账号一致 | 你每周做的功能，就是每周的文章选题 |
| 可视化强 | 有页面、有数据、有热榜，适合截图和演示 |

### 1.3 不做什么（很重要）

- 不做小红书/抖音的全量克隆；
- 不做私信、视频、直播、支付、会员；
- 不做推荐算法，最多做基于标签的简单排序；
- 不一开始上微服务/K8s，采用**模块化单体**；
- 不做多端 App，一个响应式 Web + 管理后台足够。

---

## 2. 最终成品长什么样

### 2.1 用户端页面

| 页面 | 核心内容 |
|---|---|
| 登录/注册 | 邮箱 + 密码，JWT 登录，找回密码（可选） |
| 首页 | 最新 / 热门 / 关注 三个 Tab，卡片流 |
| 帖子详情 | 正文（Markdown 渲染）、图片、作者、点赞/收藏/评论 |
| 发布页 | 标题、正文、最多 9 张图、标签、草稿/发布 |
| 个人主页 | 头像、简介、帖子、关注/粉丝数、关注按钮 |
| 搜索结果 | 帖子列表、关键词高亮、按时间/热度排序 |
| 通知中心 | 点赞、评论、关注三类通知，未读数，标记已读 |
| 管理后台 | 用户管理、帖子下架、评论删除、举报处理 |

### 2.2 用户完整旅程

```text
注册 → 完善资料 → 发布第一篇笔记
→ 另一个用户点赞/评论/关注
→ 作者收到通知
→ 笔记进入热榜/被搜索到
→ 管理员处理一次违规内容
```

这条链路能跑通，项目就算"完整"，而不是一堆孤立接口。

### 2.3 最终演示物

- 一个公网 HTTPS 地址，手机和电脑都能打开；
- 一个 GitHub 仓库，`docker compose up` 能本地跑起来；
- 一份 README：架构图、功能截图、快速开始、技术决策；
- 一份 API 文档（Swagger/OpenAPI）；
- 一份压测报告；
- 一个 3 分钟演示视频；
- 24 篇左右的开发日志/文章。

---

## 3. 功能范围

### P0：必须完成（核心闭环）

| 模块 | 功能 |
|---|---|
| 认证 | 注册、登录、JWT、刷新 Token、退出、BCrypt 密码 |
| 用户 | 个人资料、头像、我的帖子、关注/粉丝列表 |
| 内容 | 发帖、编辑、删除、草稿、图文（最多 9 图）、标签 |
| 浏览 | 最新流、帖子详情、标签页、作者页 |
| 互动 | 一级/二级评论、帖子点赞、评论点赞、收藏 |
| 关系 | 关注、取关、关注数/粉丝数 |
| 通知 | 点赞/评论/关注通知、未读数、标记已读 |
| 搜索 | 标题/正文/标签搜索、分页 |
| 管理 | 用户封禁、帖子下架、评论删除、举报处理 |
| 上传 | 图片上传、格式/大小校验、缩略图（可选） |

### P1：体现深度（至少完成 4 项）

| 模块 | 功能 |
|---|---|
| 关注 Feed | 关注流，推拉结合或读时聚合 |
| 热榜 | Redis ZSet + 时间衰减 |
| 缓存 | 帖子详情、用户信息、热榜；防穿透/击穿/雪崩 |
| 消息队列 | 通知异步化、点赞数异步落库、死信队列 |
| 限流 | 登录/发帖/评论接口限流，Redis + Lua |
| 幂等 | 点赞、评论、关注防重复 |
| 可观测性 | Prometheus + Grafana + Trace ID |
| 压测 | JMeter/wrk，100 QPS 报告 |
| 搜索增强 | Elasticsearch（可选） |

### P2：有余力再做

- 基于标签的相似内容推荐；
- 学习打卡/学习小组；
- 收藏夹分类；
- 站内私信；
- 多端小程序；
- 图片 CDN/对象存储签名 URL。

> **范围纪律**：P0 没跑通之前，不碰 P2。P1 最多选 4 项，选最想讲清楚的。

---

## 4. 技术架构

### 4.1 总体架构

```mermaid
flowchart LR
    U[浏览器 / Vue 3] --> N[Nginx]
    N --> A[Spring Boot 3<br/>模块化单体]
    A --> M[(MySQL 8)]
    A --> R[(Redis 7)]
    A --> Q[(RabbitMQ)]
    A --> O[(MinIO / 阿里云 OSS)]
    A --> S[(Elasticsearch<br/>P2 可选)]
    A --> P[Prometheus]
    P --> G[Grafana]
    A --> L[日志 + Trace ID]
```

### 4.2 技术栈

| 层 | 选型 | 说明 |
|---|---|---|
| 语言 | Java 21 | LTS，生态成熟 |
| 框架 | Spring Boot 3.x | Web、Security、Validation、Actuator |
| ORM | MyBatis-Plus | SQL 可控，适合学习 |
| 数据库 | MySQL 8 | 主存储，Flyway 管理表结构 |
| 缓存 | Redis 7 | 详情缓存、点赞、热榜、限流、未读数 |
| 消息 | RabbitMQ 3 | 通知、异步落库、死信 |
| 对象存储 | MinIO / OSS | 图片；本地开发用 MinIO |
| 搜索 | MySQL 全文索引 → Elasticsearch | 先简单，后升级 |
| 前端 | Vue 3 + Vite + Element Plus | 只做必要页面，不雕花 |
| 部署 | Docker Compose + Nginx | 单机足够，不上 K8s |
| CI | GitHub Actions | 测试、构建、镜像 |
| 监控 | Actuator + Micrometer + Prometheus + Grafana | 4 个黄金指标 |
| 测试 | JUnit 5 + Mockito + Testcontainers | 单测 + 集成测试 |

### 4.3 模块划分（模块化单体）

```text
com.pagehub
├── auth          # 注册、登录、JWT、权限
├── user          # 用户资料、关注关系
├── content       # 帖子、标签、图片
├── social        # 点赞、收藏、评论
├── feed          # 最新流、关注流、热榜
├── notification  # 通知、未读数
├── search        # 搜索
├── admin         # 管理后台
└── common        # 统一响应、异常、工具、配置
```

规则：

- 每个模块有自己的 controller/service/repository/domain/dto；
- 模块之间只通过 service 接口或领域事件交互，不直接查对方的表；
- 先单体，等某个模块真的成为瓶颈，再拆服务。

---

## 5. 数据模型

| 表 | 关键字段 | 关键索引/约束 |
|---|---|---|
| `user` | id, email, password_hash, nickname, avatar_url, bio, role, status, created_at | unique(email) |
| `post` | id, author_id, title, content_md, cover_url, status, like_count, comment_count, view_count, hot_score, created_at | idx(author_id, created_at), idx(status, created_at) |
| `post_image` | id, post_id, url, sort | idx(post_id) |
| `tag` | id, name | unique(name) |
| `post_tag` | post_id, tag_id | pk(post_id, tag_id) |
| `comment` | id, post_id, user_id, parent_id, content, like_count, status, created_at | idx(post_id, created_at), idx(parent_id) |
| `like` | id, user_id, target_type, target_id, created_at | unique(user_id, target_type, target_id) |
| `bookmark` | id, user_id, post_id, created_at | unique(user_id, post_id) |
| `follow` | id, follower_id, followee_id, created_at | unique(follower_id, followee_id) |
| `notification` | id, user_id, type, actor_id, target_type, target_id, content, is_read, created_at | idx(user_id, is_read, created_at) |
| `file` | id, uploader_id, url, size, mime, created_at | idx(uploader_id) |

设计原则：

- 计数（点赞数、评论数）冗余在 `post` 上，避免每次 count；
- 点赞表用唯一索引保证幂等；
- 通知表按用户 + 已读 + 时间建联合索引；
- 所有表带 `created_at`，软删除用 `status` 或 `deleted_at`；
- 时间统一 UTC 存储，展示时转时区。

---

## 6. API 设计（核心）

### 认证与用户

```http
POST   /api/auth/register
POST   /api/auth/login
POST   /api/auth/refresh
POST   /api/auth/logout

GET    /api/users/{id}
PUT    /api/users/me
GET    /api/users/{id}/posts
GET    /api/users/{id}/followers
GET    /api/users/{id}/following
POST   /api/users/{id}/follow
DELETE /api/users/{id}/follow
```

### 内容与互动

```http
GET    /api/posts?sort=latest&cursor=...
POST   /api/posts
GET    /api/posts/{id}
PUT    /api/posts/{id}
DELETE /api/posts/{id}

GET    /api/posts/{id}/comments
POST   /api/posts/{id}/comments
DELETE /api/comments/{id}

POST   /api/posts/{id}/likes
DELETE /api/posts/{id}/likes
POST   /api/comments/{id}/likes
DELETE /api/comments/{id}/likes

POST   /api/posts/{id}/bookmarks
DELETE /api/posts/{id}/bookmarks
```

### Feed、搜索、通知

```http
GET    /api/feed/latest?cursor=...
GET    /api/feed/following?cursor=...
GET    /api/feed/hot?limit=20
GET    /api/search?q=redis&type=post&cursor=...

GET    /api/notifications?cursor=...
GET    /api/notifications/unread-count
POST   /api/notifications/read
```

### 上传与管理

```http
POST   /api/upload/image
GET    /api/admin/users?keyword=...
POST   /api/admin/users/{id}/ban
POST   /api/admin/posts/{id}/unpublish
DELETE /api/admin/comments/{id}
GET    /api/admin/reports
POST   /api/admin/reports/{id}/handle
```

约定：

- 统一响应：`{ code, message, data, traceId }`；
- 列表用游标分页（`cursor` + `limit`），不用深 offset；
- 写接口支持 `Idempotency-Key`（点赞/评论/发帖可选）；
- 错误码分段：1xxx 参数、2xxx 认证、3xxx 业务、5xxx 系统。

---

## 7. 非功能指标

### 7.1 目标规模（个人项目，不吹牛）

| 指标 | 目标 |
|---|---|
| DAU | 100–500 |
| 峰值 QPS | 50–100 |
| 帖子详情 P99 | < 100ms（命中缓存） |
| Feed P99 | < 300ms |
| 可用性 | 99.5%（单机 + 自动重启） |
| 数据备份 | 每日一次，保留 7 天 |

### 7.2 安全

- 密码 BCrypt，JWT 短期 + Refresh Token；
- 所有 SQL 参数化，禁止字符串拼接；
- Markdown 渲染做 XSS 过滤；
- 图片校验 MIME/大小/尺寸，存储用随机文件名；
- 登录、发帖、评论限流；
- 管理接口 RBAC + 二次校验；
- 日志脱敏：不打印密码、Token、手机号、邮箱全文。

### 7.3 可观测性

- 指标：QPS、P99、错误率、JVM 内存/GC、Hikari 连接池、Redis 命中率、MQ 堆积；
- 日志：JSON 格式 + traceId + userId + path；
- 告警：错误率 > 5%、P99 > 1s、磁盘 > 80%、MQ 堆积 > 1000；
- 一个 Grafana 面板截图，放进 README。

---

## 8. 24 周里程碑

| 里程碑 | 时间 | 交付物 | 验收标准 |
|---|---|---|---|
| M1 命令行版 | W4 | 本地内容管理器 | 能发帖、删帖、搜索、导出，代码分模块 |
| M2 手写 HTTP | W8 | 浏览器可访问的只读 Feed | 不依赖框架，能处理并发请求 |
| M3 核心 API | W12 | Spring Boot + MySQL + Redis + JWT | 注册→发帖→评论→点赞全链路通 |
| M4 上线 | W16 | 公网 HTTPS + Docker + CI | 别人能打开并使用；重启不丢数据 |
| M5 社区能力 | W20 | 关注流、热榜、通知、搜索、限流、监控 | 通知 3 秒内到达；热榜可解释 |
| M6 打磨 | W24 | 压测报告、文档、演示视频、简历 | 100 QPS 下 P99 < 300ms，错误率 < 1% |

---

## 9. 最终交付物清单

### 代码仓库

```text
pagehub/
├── backend/
│   ├── src/main/java/com/pagehub/...
│   └── src/test/java/...
├── frontend/
├── deploy/
│   ├── docker-compose.yml
│   ├── nginx.conf
│   └── init.sql
├── docs/
│   ├── architecture.md
│   ├── database.md
│   ├── api.md
│   ├── deployment.md
│   └── load-test.md
├── .github/workflows/ci.yml
└── README.md
```

### 文档

- README：项目简介、截图、架构图、快速开始、技术决策；
- 架构文档：模块划分、关键流程时序图；
- 数据库文档：ER 图、表说明、索引设计；
- API 文档：OpenAPI/Swagger；
- 部署文档：从空服务器到 HTTPS 的完整步骤；
- 压测报告：场景、QPS、P99、瓶颈、优化前后对比；
- 复盘文章：做对了什么、做错了什么、如果重来怎么改。

### 展示物

- 3 分钟演示视频（注册→发帖→互动→通知→搜索→后台）；
- 5–8 张高质量截图；
- 一张架构图；
- 一份 1 页简历项目描述；
- 24 篇左右的学习文章（公众号/小红书）。

---

## 10. 端到端验收脚本

按顺序执行，全部通过才算完成：

1. 新用户 A 注册、登录，完善头像和简介。
2. A 发布一篇带 3 张图、2 个标签的笔记。
3. 用户 B 注册、登录，点赞、评论、关注 A。
4. A 在 3 秒内收到通知，未读数 +1。
5. B 在搜索框输入标签词，能找到 A 的笔记。
6. 笔记互动后进入热榜，排序符合热度规则。
7. 管理员下架一篇违规笔记，用户访问返回 404/已下架。
8. 重启应用和数据库容器，数据仍然存在。
9. 用 JMeter 压测 50 并发，P99 < 300ms，错误率 < 1%。
10. 从备份恢复一次数据库，数据完整。

---

## 11. 面试怎么讲（三个深水区故事）

### 故事 1：点赞数一致性

- 问题：点赞要快，计数还要准，数据库不能被打爆。
- 方案：Redis 计数 + DB 唯一索引防重 + MQ 异步落库 + 定时对账。
- 取舍：允许短暂不一致，保证最终一致；读多写少的场景优先缓存。
- 追问：Redis 挂了怎么办？重复点赞怎么防？对账发现差异怎么修？

### 故事 2：关注 Feed 流

- 问题：关注的人多了，读时聚合会慢；写时扩散又有大 V 问题。
- 方案：早期读时聚合（简单、够用）；后期普通用户推、大 V 拉，推拉结合。
- 取舍：500 DAU 不值得上复杂架构，先保证正确性和可维护性。
- 追问：怎么分页？怎么保证不重复？大 V 发帖怎么处理？

### 故事 3：缓存与热榜

- 问题：帖子详情读多写少，热榜要实时。
- 方案：Cache-Aside + TTL 随机 + 空值缓存 + 互斥锁重建；热榜 Redis ZSet + 时间衰减。
- 取舍：缓存一致性优先保证最终一致；热榜允许分钟级延迟。
- 追问：穿透/击穿/雪崩分别怎么防？热 Key 怎么发现？

---

## 12. 如果时间不够，按这个顺序砍

| 优先级 | 先砍 | 替代方案 |
|---|---|---|
| 1 | Elasticsearch | MySQL 全文索引/LIKE |
| 2 | MinIO | 本地磁盘 + Nginx 静态文件 |
| 3 | RabbitMQ | Spring `@Async` + 事件 |
| 4 | Grafana | Actuator + 日志 |
| 5 | 管理后台 UI | 只保留管理 API |
| 6 | 热榜 | 按时间排序 |

**永远不砍**：注册登录、发帖、评论、点赞、关注、通知、部署上线、README/架构图。

---

## 13. 项目命名与一句话介绍

- 中文名：**页间**
- 英文名：**PageHub**
- Slogan：**把学到的东西，写成能被看见的页面。**
- 简历一句话：

> 独立设计并实现学习型内容社区 PageHub，基于 Spring Boot 3 + MySQL + Redis + RabbitMQ，支持图文发布、评论点赞、关注 Feed、热榜、搜索与通知；使用 Docker Compose 部署于云服务器，通过 Prometheus/Grafana 监控，压测 100 QPS 下 P99 < 300ms。

---

*这个项目的价值不在于功能多，而在于：每一行代码你都能解释为什么这么写，每一个技术选型你都能说出取舍。*
