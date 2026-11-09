# Week 03：文件持久化（进行中）

> 目标：程序退出后数据还在；重启后 ID 不回退；文件损坏时有明确错误。  
> 起点：W2 的三层结构（Post / PostService / PageHubCli）。  
> 讲义：`docs/week-03.md`。

## 本周要新增

- `StorageException`：把 `IOException` 包装成可读的业务错误。
- `PostStorage`：负责 `load()` / `save()`，使用 UTF-8、try-with-resources、临时文件 + 原子移动。
- `PostService`：构造时加载，增删改后保存，`nextId = maxId + 1`。
- `PageHubCli`：启动时初始化存储，捕获 `StorageException` 并友好提示。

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

## 验收

见 `docs/week-03.md` 第 8 节。
