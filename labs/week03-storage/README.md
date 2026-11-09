# Week 03：文件持久化（PageHub CLI v0.3）

把 `List<Post>` 从内存搬到磁盘：关掉程序再打开，数据还在；重启后 ID 不回退；文件损坏时给一句人能读懂的错误。

起点是 W2 的三层结构（`Post` / `PostService` / `PageHubCli`），讲义见 `docs/week-03.md`。

## 本周新增

- `StorageException`：把 `IOException` 和解析失败包装成可读的业务错误。
- `PostStorage`：负责 `load()` / `save()`，UTF-8、try-with-resources、临时文件 + 原子移动。
- `PostService`：构造时加载，增删改后保存，`nextId = maxId + 1`。
- `PageHubCli`：启动时初始化存储，捕获 `StorageException` 并友好提示。

## 分层

```text
PageHubCli（界面层）  —— 菜单、输入、输出
     ↓ 调用
PostService（业务层） —— 增删改查、分配 ID、改完就存
     ↓ 管理
PostStorage（存储层） —— 文件 ↔ List<Post>
     ↓
data/posts.db
```

| 类 | 职责 | 不应该做什么 |
|---|---|---|
| `Post` | 保存字段，提供 getter / `update` / `preview` | 不读 `Scanner`，不碰文件 |
| `PostService` | 管理 `List<Post>`、`nextId`、每次改动后落盘 | 不读输入，不知道文件是 TSV 还是 JSON |
| `PostStorage` | 序列化 / 反序列化、原子写入 | 不分配 ID，不打印 |
| `PageHubCli` | 菜单循环、输入、输出、异常提示 | 不直接操作集合，不写业务规则 |

## 代码结构

| 成员 | 所在类 | 作用 |
|---|---|---|
| `main` | `PageHubCli` | 读取 `pagehub.data`、初始化存储、统一捕获异常 |
| `runMenuLoop` | `PageHubCli` | 菜单循环（被 `main` 包在 try 里） |
| `preview` | `Post` | 正文摘要（截断加省略号） |
| `create` / `update` / `delete` | `PostService` | 改集合 + `storage.save(posts)` |
| `load` / `save` | `PostStorage` | 文件读写 |
| `encode` / `decode` | `PostStorage` | Base64 ↔ UTF-8 文本 |

## 数据文件

默认：`data/posts.db`（相对于运行目录，已被 `.gitignore` 忽略）。

格式（TSV + Base64）：

```text
# PageHub v1
1	<base64(title)>	<base64(content)>	<base64(author)>
2	...
```

Base64 是为了避免标题/正文里的制表符、换行、引号破坏格式。代价是文件不直观；W9 接 Jackson/数据库时会换成 JSON/表。

## 运行

```bash
cd outputs/pagehub
source scripts/java-env.sh
cd labs/week03-storage
./run.sh
```

想换数据文件（例如试玩）：

```bash
java -Dpagehub.data=out/try/posts.db -cp out PageHubCli
```

## 写入为什么是「先写 .tmp 再 move」

```text
写 posts.db.tmp（旧文件不动）
        ↓
写完、flush、close
        ↓
ATOMIC_MOVE 覆盖 posts.db
```

写 tmp 失败或中途被杀，旧文件仍然完整；move 是同一文件系统内的原子替换，不会出现半个文件。

## 已知限制（故意保留）

1. 每次改动都全量重写文件，数据量大时效率低 → W9 接数据库。
2. 保存失败时内存已改、磁盘没改，当前取舍是直接退出（进程一退，不一致也就不存在了）。
3. 不支持标签、图片 → 后续逐步加。
4. `findById` 仍是 O(n) → 数据量大了再加 `Map<Long, Post>` 索引。

## 与 W2 的差异

| 项 | W2 | W3 |
|---|---|---|
| 存储 | 内存 `List<Post>`，退出即丢 | `data/posts.db`，退出重启仍在 |
| 重启后 `nextId` | 恒从 1 开始 | `max(id) + 1`，不复用旧 ID |
| 读写失败 | 无处可失败 | `IOException` → `StorageException` → 一行提示 |
| 写入方式 | — | 临时文件 + 原子移动 |

## 验证

```bash
./smoke-test.sh
```

冒烟测试用四个独立 `java` 进程模拟三次重启，数据文件放在 `out/` 下的临时目录：

1. 发布 A、B → 断言 `编号 #1`、`编号 #2`；
2. 重启查看 → 断言 `共 2 条笔记`；
3. 编辑 B、删除 A、再发布 C → 断言 `已更新 #2`、`已删除 #1`、`编号 #3`；
4. 再次重启 → 只剩 `#2` 和 `#3`，且 `#1` 不出现。

另外还断言：文件首行是 `# PageHub v1`、每行 4 个字段、没有残留 `.tmp`、父目录不存在时能自动创建、损坏文件启动时提示「第 2 行格式错误」且不打印堆栈。

## 练习

见 `docs/week-03.md` 第 8 节验收清单与第 12 节面试延伸。
