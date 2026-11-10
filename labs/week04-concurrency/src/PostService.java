import java.util.ArrayList;
import java.util.List;

/**
 * 笔记的业务层：管集合、发 ID、做增删改查、把改动落盘。
 *
 * 不读输入、不打印，只接收已经校验好的参数，返回结果。
 * 也不关心文件里是 TSV 还是 JSON —— 那是 PostStorage 的事。
 *
 * W4 起所有读写方法都加 synchronized：锁的是 this。
 * 同一时刻只有一个线程能进入这些方法，于是
 * 「发 ID（nextId++）+ 改集合（posts.add）+ 落盘（storage.save）」变成一个整体，
 * 不会再出现两条笔记拿同一个 ID、或 save 遍历时被别人 add。
 *
 * 代价：锁里含磁盘 IO，8 个线程实际在排队，吞吐可能还不如单线程。
 * 先保证正确，再谈快 —— 提速方向见 docs/week-04.md 第 6 节 Step 4。
 */
public class PostService {

    private final List<Post> posts = new ArrayList<>();
    private final PostStorage storage;

    // 只在创建时自增。删除不回退，所以 ID 永远稳定。
    private long nextId;

    public PostService(PostStorage storage) {
        this.storage = storage;
        posts.addAll(storage.load());

        // 关键：重启后不能从 1 重新开始，否则新笔记会和旧笔记撞 ID。
        nextId = posts.stream()
                .mapToLong(Post::getId)
                .max()
                .orElse(0) + 1;
    }

    /**
     * 单条创建：走的是和批量创建同一条路径，失败时内存不会被弄脏。
     */
    public synchronized Post create(String title, String content, String author) {
        return createAll(List.of(new NewPost(title, content, author))).get(0);
    }

    /**
     * 批量创建：先算好新列表 → 保存成功 → 才提交内存。
     *
     * 顺序很重要。如果像 W3 那样边往 posts 里加边保存：
     *   posts.add(...)     ← 内存已经变了
     *   storage.save(...)  ← 这里抛异常
     * 调用方会看到「导入失败」，但 list 里已经能查到这批数据，
     * 下一次任意一次成功的保存还会把它们写进磁盘，失败批次消耗的 ID 也回不来。
     *
     * 现在的做法是「磁盘全成或全败」升级成「内存也全成或全败」：
     *   1. 用局部变量 id 推演新 ID，不动 nextId；
     *   2. 拼出「保存后的完整列表」next，不动 posts；
     *   3. 保存成功后才 posts.addAll + 提交 nextId。
     *
     * 代价是每次保存都要复制一份完整列表（O(n) 内存），可接受；
     * 想省掉这份复制，就得让存储层支持追加，那是 W9 接数据库的事。
     */
    public synchronized List<Post> createAll(List<NewPost> newPosts) {
        List<Post> created = new ArrayList<>(newPosts.size());

        // 先推演 ID，nextId 保持不动，失败时不用回滚。
        long id = nextId;
        for (NewPost newPost : newPosts) {
            created.add(new Post(id++, newPost.title(), newPost.content(), newPost.author()));
        }

        if (created.isEmpty()) {
            return created;
        }

        // 拼出「保存后的完整列表」，此时 posts / nextId 都还是原样。
        List<Post> next = new ArrayList<>(posts.size() + created.size());
        next.addAll(posts);
        next.addAll(created);

        storage.save(next); // 抛异常就到此为止，内存保持原样

        // 只有落盘成功，才提交内存状态。
        posts.addAll(created);
        nextId = id;
        return created;
    }

    /**
     * 返回副本，避免外部拿到内部集合后直接 clear()。
     */
    public synchronized List<Post> findAll() {
        return List.copyOf(posts);
    }

    /**
     * 按 id 找笔记，找不到返回 null。数据量小，O(n) 够用。
     */
    public synchronized Post findById(long id) {
        for (Post post : posts) {
            if (post.getId() == id) {
                return post;
            }
        }
        return null;
    }

    /**
     * 标题/正文/作者任一命中关键词即可，忽略大小写。
     */
    public synchronized List<Post> search(String keyword) {
        String lower = keyword.toLowerCase();
        List<Post> result = new ArrayList<>();

        for (Post post : posts) {
            boolean hit = post.getTitle().toLowerCase().contains(lower)
                    || post.getContent().toLowerCase().contains(lower)
                    || post.getAuthor().toLowerCase().contains(lower);

            if (hit) {
                result.add(post);
            }
        }

        return result;
    }

    /**
     * 找到就改，返回是否改成功。
     *
     * 保存失败会抛 StorageException，此时内存已改、磁盘没改。
     * 当前取舍是让 CLI 直接退出（进程一退，不一致也就不存在了）。
     */
    public synchronized boolean update(long id, String title, String content) {
        Post post = findById(id);
        if (post == null) {
            return false;
        }
        post.update(title, content);
        storage.save(posts);
        return true;
    }

    /**
     * 按对象删，而不是按下标删 —— 这样就绕开了 remove(int) 的歧义。
     */
    public synchronized boolean delete(long id) {
        Post post = findById(id);
        if (post == null) {
            return false;
        }
        posts.remove(post);
        storage.save(posts);
        return true;
    }

    public synchronized int count() {
        return posts.size();
    }
}
