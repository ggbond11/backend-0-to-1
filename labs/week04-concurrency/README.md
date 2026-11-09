# Week 04：并发入门 + CLI v1.0（进行中）

> 目标：用线程池批量导入，先观察数据错乱，再用锁修好；最后打成可执行 jar。  
> 起点：W3 的四层结构（Post / PostService / PostStorage / PageHubCli）。  
> 讲义：`docs/week-04.md`。

## 本周要完成

- [ ] `BatchImporter`：顺序导入 + 线程池并发导入。
- [ ] `ConcurrencyTest`：8 线程 × 100 条，验证 ID 唯一、数量正确、重启后还在。
- [ ] `PostService`：批量保存（`createAll`）+ 线程安全（先 `synchronized`）。
- [ ] CLI 菜单 7：批量导入。
- [ ] `build.sh`：编译 + 打可执行 jar。
- [ ] 冒烟测试覆盖批量导入和 jar。

## 示例数据

`samples/import-sample.tsv`，每行：

```text
title \t content \t author
```

## 运行

```bash
cd outputs/pagehub
source scripts/java-env.sh
cd labs/week04-concurrency
./run.sh
```

## 先看它怎么坏

先不要加锁，直接用 8 个线程跑 `ConcurrencyTest`，记录失败现象：

- 重复 ID；
- 丢数据；
- `ConcurrentModificationException`；
- `.tmp` 文件冲突；
- 导入 1000 条越来越慢。

再看 `docs/week-04.md` 的修复步骤。
