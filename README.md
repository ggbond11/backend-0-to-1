# PageHub / 页间

> 把学到的东西，写成能被看见的页面。

一个从 0 到 1 的学习型内容社区：注册登录、发布图文笔记、评论点赞、关注作者、关注流、热榜、搜索、通知、管理后台。

这个仓库同时是：

- 我的后端学习记录；
- 一个可以上线、可以写进简历的完整项目；
- 公众号/小红书「从 0 到 1 做内容社区」系列的素材库。

## 当前进度

- [x] W0 环境准备（JDK 21 / Git / 项目结构）
- [x] W1 初版：CLI v0.1 跑通（发布、列表、搜索、删除）
- [x] W1 练习：编辑功能
- [x] W2 面向对象重构（Post、PostService、List、稳定 ID）
- [x] W3 文件持久化（PostStorage、原子写入、异常处理）
- [x] W4 并发入门 + CLI v1.0（线程池批量导入、线程安全、jar）
- [x] W5 网络实验：TCP Echo + curl/nc + 请求生命周期图
- [x] W5 公众号初稿：`docs/content/week-05-draft.md`
- [ ] W5 小红书 2 篇（待从公众号稿拆分）
- [x] W6 操作系统 / IO 模型：阻塞 vs NIO + 系统排查
- [ ] W6 内容输出：公众号 / 小红书
- [x] W7 MySQL：100 万行实验库 + B+ 树 / 事务 / 日志 / EXPLAIN 讲义
- [ ] W8 数据结构 + 手写 HTTP Server
- [ ] W9–12 Spring Boot + MySQL + Redis + JWT
- [ ] W13–16 Docker + CI/CD + 上线
- [ ] W17–20 Feed / 热榜 / 通知 / 搜索 / 监控
- [ ] W21–24 压测、优化、文档、演示

## 快速开始

```bash
# 1. 加载 JDK（当前机器的 JDK 未加入系统 PATH）
source scripts/java-env.sh

# 2. 运行第一周的 CLI（最新版在 labs/week04-concurrency）
cd labs/week01-cli
./run.sh

# 最新版：CLI v1.0，带批量导入
# cd labs/week04-concurrency && ./run.sh
```

W7 的 MySQL 实验（需要 Docker Desktop 在运行）：

```bash
cd labs/week07-mysql
./up.sh                                  # 首次初始化 100 万行，约 30 秒~3 分钟
./scripts/run-index-experiments.sh       # 索引 / EXPLAIN 九组实验
./scripts/run-isolation.sh               # 两个会话看隔离级别
```

不想用脚本的话，手动编译：

```bash
mkdir -p out
javac -encoding UTF-8 -d out src/PageHubCli.java
java -cp out PageHubCli
```

## 目录结构

```text
pagehub/
├── docs/
│   ├── roadmap.md          # 24 周学习路线
│   ├── product-spec.md     # 最终项目规格
│   ├── week-01.md ~ week-07.md  # 各周讲义
│   └── learning-log.md     # 每日/每周学习日志
├── labs/
│   ├── week01-cli/         # 第 1 周：数组版内容管理器
│   ├── week02-oop/         # 第 2 周：面向对象重构
│   ├── week03-storage/     # 第 3 周：文件持久化
│   ├── week04-concurrency/ # 第 4 周：并发导入 + CLI v1.0
│   ├── week05-network/     # 第 5 周：TCP Echo + 网络笔记
│   ├── week06-os/          # 第 6 周：阻塞 IO vs NIO + 系统排查
│   └── week07-mysql/       # 第 7 周：100 万行索引 / 事务实验

├── scripts/
│   └── java-env.sh         # 本机 JDK 环境
└── README.md
```

后面的 `backend/`（Spring Boot）、`frontend/`（Vue 3）、`deploy/`（Docker/Nginx）会在对应阶段加入。

## 项目路线

| 阶段 | 时间 | 产出 |
|---|---|---|
| Java 与编程思维 | W0–4 | 命令行版内容管理器 |
| 计算机基础 | W5–8 | 手写 HTTP Server + 只读 Feed |
| Web 后端 | W9–12 | Spring Boot 核心 API |
| 工程化上线 | W13–16 | 公网 HTTPS + Docker + CI |
| 社区能力 | W17–20 | 关注流、热榜、通知、搜索、监控 |
| 项目打磨 | W21–24 | 压测、优化、文档、演示 |

详细计划见 [docs/roadmap.md](docs/roadmap.md)，最终功能与验收标准见 [docs/product-spec.md](docs/product-spec.md)。

## 每周节奏

- 周二–周五：每天 1.5h，45min 输入 + 45min 编码
- 周六：3–4h 推进项目
- 周日：2–3h 写文章、做图、复盘
- 每周至少 4 天有 commit

## 学习原则

1. 只学一个技术栈，6 个月内不换。
2. 每 2 周必须有一个能运行的产物。
3. 学 1 小时，至少写 1 小时代码。
4. 每周输出 1 篇公众号 + 2 篇小红书；讲不清就是没学会。
5. 先跑起来，再求理解；先单体，再微服务。

## 联系与更新

- 公众号：待填写
- 小红书：待填写
- 更新频率：每周日
