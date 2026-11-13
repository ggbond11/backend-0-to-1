import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * W6 对照组：阻塞 IO + 固定线程池。
 *
 * 主线程只做 accept，每个连接交给一个 worker，worker 里 readLine() 会阻塞。
 * 它和 NioEchoServer 使用同一套协议（按行原样回显），方便对比线程数和内存。
 */
public class BlockingEchoServer {

    private static final int DEFAULT_PORT = 9000;
    /** accept 队列长度：已完成握手、但还没被 accept() 取走的连接最多堆这么多个。 */
    private static final int BACKLOG = 50;
    private static final int DEFAULT_WORKERS = 8;

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        int workers = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_WORKERS;

        AtomicInteger active = new AtomicInteger();
        AtomicInteger workerSeq = new AtomicInteger();
        // active 的「加/减 + 打印」必须整体互斥：
        // 否则 A 减完被调度走、B/C 先打印，日志会出现 2 → 0 → 1 这种倒序，
        // 看起来像计数泄漏，实际只是打印顺序乱了。
        Object logLock = new Object();
        ExecutorService pool = Executors.newFixedThreadPool(workers,
                task -> new Thread(task, "echo-worker-" + workerSeq.incrementAndGet()));

        // 只绑回环地址：实验阶段不要把没有认证的服务暴露到局域网。
        try (ServerSocket server = new ServerSocket(
                port, BACKLOG, InetAddress.getByName("127.0.0.1"))) {

            System.out.println("Echo Server listening on 127.0.0.1:" + port + " (workers=" + workers + ")");

            while (true) {
                Socket socket = server.accept();
                // 先取地址再交给工作线程：Socket 关闭后 getRemoteSocketAddress() 会返回 null。
                String peer = String.valueOf(socket.getRemoteSocketAddress());
                synchronized (logLock) {
                    int now = active.incrementAndGet();
                    System.out.println("client connected: " + peer + ", active=" + now);
                }

                pool.execute(() -> {
                    try {
                        handle(socket);
                    } finally {
                        synchronized (logLock) {
                            int left = active.decrementAndGet();
                            System.out.println("client closed: " + peer + ", active=" + left);
                        }
                    }
                });
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void handle(Socket socket) {
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8));
             // autoFlush=true：println 之后立刻 flush，否则客户端会一直等
             PrintWriter out = new PrintWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

            String line;
            // readLine 以 \n 为消息边界；客户端必须发换行，否则这里一直阻塞。
            while ((line = in.readLine()) != null) {
                out.println(line);
            }
        } catch (IOException e) {
            // 单个客户端出错不能拖垮整个服务端，记一行日志就够了。
            System.err.println("client error: " + e.getMessage());
        }
    }
}
