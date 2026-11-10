/**
 * 批量创建的入参：一条还没分配 ID 的笔记。
 *
 * 用 record 而不是完整 Post，是因为它只是「三个字段的载体」，没有行为：
 * ID 由 PostService 统一发，调用方不该自己造。
 */
public record NewPost(String title, String content, String author) {
}
