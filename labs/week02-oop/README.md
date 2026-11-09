# Week 02：PageHub CLI v0.2（面向对象重构）

把 W1 的「三个平行数组 + 一堆 static 方法」重构成 `Post` + `PostService` + `PageHubCli`。
功能不变，但 ID 稳定、职责分层、结构可扩展。

## 功能

- 发布笔记（标题、正文、作者）
- 查看全部（带正文摘要）
- 搜索（标题/正文/作者，忽略大小写）
- 删除（按编号）
- 编辑（按编号，回车保留原值）
- 退出

## 运行

```bash
cd outputs/pagehub
source scripts/java-env.sh
cd labs/week02-oop
./run.sh
```

## 分层

```text
PageHubCli（界面层）  —— 菜单、输入、校验、输出
     ↓ 调用
PostService（业务层） —— 增删改查、分配 ID
     ↓ 管理
List<Post>（数据层）  —— 一条笔记就是一个对象
```

| 类 | 职责 | 不应该做什么 |
|---|---|---|
| `Post` | 保存字段，提供 getter / `update` / `preview` | 不读 `Scanner`，不打印菜单 |
| `PostService` | 管理 `List<Post>`，`nextId` 分配 ID | 不读输入，不关心菜单 |
| `PageHubCli` | 菜单循环、输入、输出 | 不直接操作集合，不写业务规则 |

## 代码结构

| 成员 | 所在类 | 作用 |
|---|---|---|
| `main` | `PageHubCli` | 程序入口，菜单循环 |
| `publish` / `listPosts` / `search` / `deletePost` / `editPost` | `PageHubCli` | 界面层各菜单动作 |
| `printPost` | `PageHubCli` | 统一的单条输出格式 |
| `parseId` | `PageHubCli` | 编号转 `long`，非数字返回 `null` |
| `preview` | `Post` | 正文摘要（截断加省略号） |
| `create` / `findAll` / `findById` / `search` / `update` / `delete` / `count` | `PostService` | 集合与 ID 的业务操作 |

## 已知限制（故意保留）

1. 数据只在内存，退出即丢失 → W3 用文件 IO 解决。
2. 不支持标签、图片 → 后续逐步加。
3. `findById` 是 O(n) 线性查找 → 数据量大了再加 `Map<Long, Post>` 索引。

## 与 W1 的差异

| 项 | W1 | W2 |
|---|---|---|
| 存储 | `titles` / `contents` / `authors` 三个数组 + `count` | `List<Post>` |
| 编号 | 数组下标，删除后变化 | `nextId++`，删除后不回退 |
| 删除 | 三个数组各挪一遍，漏一个就错位 | `posts.remove(post)` |
| 容量 | 固定 100，满了拒绝 | `ArrayList` 自动扩容 |
| 职责 | 全在 `PageHubCli` | 界面 / 业务 / 领域三层 |

## 验证

```bash
./smoke-test.sh
```

冒烟测试覆盖：发布 A、发布 B → 编辑 B（空正文保留原值）→ 搜索新标题 → 删除 A → 再发布 C，
断言删除 `id=1` 后 B 仍是 `#2`、新发布的 C 是 `#3`。

## 练习

见 `docs/week-02.md`。
