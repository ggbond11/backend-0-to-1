# Week 01：PageHub CLI v0.1

用数组和方法实现一个内存版内容管理器。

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
cd labs/week01-cli
./run.sh
```

## 已知限制（故意保留）

1. 数据只在内存，退出即丢失 → W3 用文件 IO 解决。
2. 用数组下标当 ID，删除后编号会变 → W2 用 `Post` 对象 + 唯一 ID 解决。
3. 不支持标签、图片 → 后续逐步加。

## 代码结构

| 方法 | 作用 |
|---|---|
| `main` | 程序入口，菜单循环 |
| `publish` | 发布笔记 |
| `listPosts` | 查看全部 |
| `search` | 关键词搜索 |
| `deletePost` | 删除并挪动数组 |
| `editPost` | 按编号改标题/正文，空回车保留原值 |
| `preview` | 正文摘要 |
| `readLine` / `readRequired` | 输入工具 |

## 练习

见 `docs/week-01.md` 第 5 节。
