/**
 * 一条笔记。
 *
 * 只负责三件事：保存字段、提供读取方法、描述自己如何展示。
 * 不读 Scanner，不打印菜单 —— 那些是界面层的事。
 */
public class Post {

    private final long id;      // 创建后不变，所以是 final
    private String title;
    private String content;
    private String author;

    public Post(long id, String title, String content, String author) {
        this.id = id;
        this.title = title;
        this.content = content;
        this.author = author;
    }

    public long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getContent() {
        return content;
    }

    public String getAuthor() {
        return author;
    }

    /**
     * 只负责赋值，不判断「空字符串要不要保留」。
     * 「空回车保留原值」是界面层的输入语义，由调用方先算好再传进来。
     */
    public void update(String title, String content) {
        this.title = title;
        this.content = content;
    }

    /**
     * 正文摘要：超过 maxLength 时截断并加省略号。
     */
    public String preview(int maxLength) {
        if (content.length() <= maxLength) {
            return content;
        }
        return content.substring(0, maxLength) + "...";
    }
}
