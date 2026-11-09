/**
 * 存储层的业务异常：把 IOException / 解析错误包装成一句能读懂的话。
 *
 * 选择 RuntimeException 而不是受检异常：
 * 1. 不想让 PostService 的每个方法都写 throws；
 * 2. 由 CLI 最外层统一捕获，打印友好提示后退出；
 * 3. 保留 cause，需要排查时还能看到原始的 IOException。
 */
public class StorageException extends RuntimeException {

    public StorageException(String message) {
        super(message);
    }

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
