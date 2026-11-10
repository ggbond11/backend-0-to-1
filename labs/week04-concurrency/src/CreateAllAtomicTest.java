import java.nio.file.Path;
import java.util.List;

/**
 * createAll 的失败原子性测试：磁盘失败时，内存和 ID 都不能被弄脏。
 *
 * 用一个「可以随时失败」的 PostStorage 子类制造保存失败，
 * 然后检查三件事：
 *   1. 第一次创建成功，ID 是 1；
 *   2. 打开失败开关后 createAll 抛异常，count() 仍然是 1，磁盘也还是 1 条；
 *   3. 关掉失败开关再创建，ID 是 2 —— 失败的那一批没有白吃 ID。
 *
 * 这比「并发 800 条全绿」更能说明失败路径是对的：
 * 主测试只证明正常路径没坏，这里证明坏掉的时候没留下垃圾。
 */
public class CreateAllAtomicTest {

    /** 可以在「保存成功」和「保存失败」之间切换的存储层。 */
    static class FlakyStorage extends PostStorage {

        boolean fail;

        FlakyStorage(Path file) {
            super(file);
        }

        @Override
        public void save(List<Post> posts) {
            if (fail) {
                throw new StorageException("boom，故意失败");
            }
            super.save(posts);
        }
    }

    public static void main(String[] args) {
        Path dataFile = Path.of("out", "atomic-" + System.currentTimeMillis() + ".db");
        FlakyStorage storage = new FlakyStorage(dataFile);
        PostService service = new PostService(storage);

        // 1. 正常创建一条
        Post first = service.create("A", "a", "tester");
        check("第一条 ID 应为 1", first.getId() == 1);
        check("创建后 count() 应为 1", service.count() == 1);

        // 2. 让保存失败，再批量创建
        storage.fail = true;
        List<NewPost> batch = List.of(
                new NewPost("B", "b", "tester"),
                new NewPost("C", "c", "tester"));

        boolean threw = false;
        try {
            service.createAll(batch);
        } catch (StorageException e) {
            threw = true;
        }
        check("createAll 保存失败时应抛 StorageException", threw);
        check("失败后 count() 应仍为 1（内存不能脏）", service.count() == 1);
        check("失败批次不应出现在 findAll 里", service.findAll().size() == 1);
        check("失败后磁盘也应仍为 1 条", new PostService(storage).count() == 1);

        // 3. 恢复保存，检查 ID 没有白白消耗
        storage.fail = false;
        Post next = service.create("D", "d", "tester");
        check("失败批次不应消耗 ID，新 ID 应为 2", next.getId() == 2);
        check("最终 count() 应为 2", service.count() == 2);
        check("重启后应为 2 条", new PostService(new PostStorage(dataFile)).count() == 2);

        System.out.println("✅ CreateAllAtomicTest passed");
    }

    private static void check(String what, boolean condition) {
        if (!condition) {
            throw new AssertionError("❌ " + what);
        }
        System.out.println("· " + what);
    }
}
