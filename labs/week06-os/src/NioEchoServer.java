import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Set;

/**
 * W6 实验组：单线程 + 单 Selector 的 NIO Echo 服务端。
 *
 * 协议和 BlockingEchoServer 完全一致（客户端按行发、服务端按字节原样回显），
 * 这样两边的线程数 / fd 数可以直接对比。
 *
 * 四条硬约束，对应代码里的四个位置：
 * 1. 一个线程一个 Selector：main 里除了 selector.select() 之外没有任何阻塞调用；
 * 2. 半包：每条连接有自己的读缓冲，读到的字节立刻拷贝进这条连接自己的待发送队列，
 *    连接之间不共享可变状态，所以 10 个并发也不会串包；
 * 3. 半写：write() 只写出去一半时，剩下的字节留在 pending 队列头，
 *    并给这个 key 按需注册 OP_WRITE；
 * 4. 清理：先 key.cancel() 再 channel.close()，fd 才不会漏。
 */
public class NioEchoServer {

    private static final int DEFAULT_PORT = 9000;
    /** accept 队列长度：已握手但还没被 accept() 取走的连接最多堆这么多个。 */
    private static final int BACKLOG = 50;
    /** 每连接的读缓冲大小：一次 read() 最多拿这么多，剩下的留在内核缓冲区等下轮事件。 */
    private static final int READ_BUFFER_SIZE = 8192;
    /** 单次事件里每个连接最多读/写几轮，避免一个狂发数据的连接把 selector 线程占死。 */
    private static final int MAX_IO_ROUNDS = 4;
    /** 单次 accept 事件最多接多少个连接，避免连接风暴把已有连接饿死；LT 下还有 backlog 会下一轮继续。 */
    private static final int MAX_ACCEPT_PER_EVENT = 16;
    /**
     * 单连接待发送字节上限，一个安全阀而不是常规手段：默认 8MiB，够「一次写 4MB 再读」的客户端用；
     * 超过才暂停读，让 TCP 窗口把压力传回客户端。
     */
    private static final int MAX_PENDING_BYTES = Integer.getInteger("pagehub.maxPendingBytes", 8 << 20);

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;

        Selector selector = Selector.open();

        ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress("127.0.0.1", port), BACKLOG);
        // 注册前必须设成非阻塞：selector 线程里调 accept/read/write 不能真的等。
        server.configureBlocking(false);
        server.register(selector, SelectionKey.OP_ACCEPT);

        System.out.println("NIO Echo Server listening on 127.0.0.1:" + port
                + " (thread=" + Thread.currentThread().getName() + ")");

        while (true) {
            // 全程唯一的阻塞点：内核告诉我们「哪些 fd 就绪」之前，这个线程在睡觉。
            selector.select();

            Set<SelectionKey> selected = selector.selectedKeys();
            Iterator<SelectionKey> it = selected.iterator();
            while (it.hasNext()) {
                SelectionKey key = it.next();
                it.remove();                    // 必须移除，否则下一轮重复处理同一个事件

                if (!key.isValid()) {
                    continue;                   // 已被 cancel，等 select 把它清出 cancelled set
                }

                try {
                    if (key.isAcceptable()) {
                        try {
                            acceptReady(selector, key);
                        } catch (IOException e) {
                            // accept 失败（例如 fd 耗尽）不能关监听 socket，否则整个服务就没了
                            System.err.println("accept error: " + e.getMessage());
                        }
                    }
                    if (key.isValid() && key.isReadable()) {
                        readReady(key);
                    }
                    if (key.isValid() && key.isWritable()) {
                        flush(key);
                    }
                } catch (CancelledKeyException e) {
                    // 前一个分支已经把这条连接关掉了，跳过即可
                } catch (IOException e) {
                    // 单个连接出错只影响自己：关掉它，主循环继续跑
                    System.err.println("client error: " + e.getMessage());
                    close(key);
                }
            }
        }
    }

    /** OP_ACCEPT：一次事件最多接 MAX_ACCEPT_PER_EVENT 个，剩下的等下一次就绪。 */
    private static void acceptReady(Selector selector, SelectionKey key) throws IOException {
        ServerSocketChannel server = (ServerSocketChannel) key.channel();
        for (int i = 0; i < MAX_ACCEPT_PER_EVENT; i++) {
            SocketChannel client = server.accept();
            if (client == null) {
                break;
            }
            client.configureBlocking(false);
            SelectionKey clientKey = client.register(selector, SelectionKey.OP_READ);
            clientKey.attach(new ClientState());    // 这条连接的缓冲区，只属于它自己
            System.out.println("client connected: " + client.getRemoteAddress());
        }
    }

    /**
     * OP_READ：把读到的字节搬进本连接的 pending 队列。
     *
     * 这里不需要理解行边界：Echo 是按字节原样回显，客户端发半行就回半行，
     * 剩下的半行下次 read 时补齐——关键是两次 read 的数据落在同一个 ClientState 里。
     */
    private static void readReady(SelectionKey key) throws IOException {
        SocketChannel client = (SocketChannel) key.channel();
        ClientState state = (ClientState) key.attachment();

        boolean gotData = false;
        for (int round = 0; round < MAX_IO_ROUNDS; round++) {
            state.in.clear();
            int n = client.read(state.in);          // 非阻塞：没数据返回 0，对端关闭返回 -1
            if (n == -1) {
                // 对端半关闭（FIN）。已经排队的回显可能还没写完，先别急着关，否则会丢最后一行。
                state.readEof = true;
                break;
            }
            if (n == 0) {
                break;                              // 内核缓冲区空了，回去 select 等下一次
            }
            state.in.flip();
            state.enqueue(state.in);                // 拷一份进本连接的队列（半行也原样保留）
            gotData = true;

            if (state.pendingBytes >= MAX_PENDING_BYTES) {
                break;                              // 写不出去就先别读，别把内存撑爆
            }
        }

        if (state.readEof && state.pendingBytes == 0) {
            close(key);
            return;
        }
        if (gotData || state.readEof) {
            flush(key);
        }
    }

    /**
     * 写：OP_READ 之后顺手 flush 一次，OP_WRITE 就绪时也走这里。
     *
     * 一条连接可能有两个待写来源（刚读完的数据、上次没写完的尾巴），
     * 所以用队列：队头没写完就停在那里，下一次 OP_WRITE 从队头继续。
     */
    private static void flush(SelectionKey key) throws IOException {
        SocketChannel client = (SocketChannel) key.channel();
        ClientState state = (ClientState) key.attachment();

        for (int round = 0; round < MAX_IO_ROUNDS; round++) {
            ByteBuffer head = state.pending.peekFirst();
            if (head == null) {
                break;
            }
            int n = client.write(head);             // 可能只写出去一半
            if (n > 0) {
                // 按「真正写出去的字节」扣减，而不是等队头写空才扣整个 capacity：
                // 否则半写期间 pendingBytes 会把已写出的前缀也算成积压，背压会提前触发。
                state.pendingBytes -= n;
            }
            if (n == 0) {
                break;                              // 发送缓冲区满了，剩下的等 OP_WRITE
            }
            if (head.hasRemaining()) {
                break;                              // 半写：head 还留在队头，下轮从这里继续
            }
            state.pending.pollFirst();
        }

        boolean backlog = !state.pending.isEmpty();
        int ops = 0;
        // 有积压或已经收到 EOF 时先不读，避免「读得比写得快」把队列越堆越大
        if (!state.readEof && state.pendingBytes < MAX_PENDING_BYTES) {
            ops |= SelectionKey.OP_READ;
        }
        if (backlog) {
            // 按需注册：只有真的写不完才关心可写，否则 OP_WRITE 几乎永远就绪，select 会空转
            ops |= SelectionKey.OP_WRITE;
        }
        key.interestOps(ops);

        if (state.readEof && !backlog) {
            close(key);                             // 半关闭 + 回显已写完，这时才真正关闭
        }
    }

    /**
     * 关闭一条连接。
     *
     * cancel() 只是把 key 标记失效、把 channel 从 selector 的注册表里摘掉；
     * 真正释放 fd 的是 channel.close()。两步少一步就会漏 fd（CLOSE_WAIT 越堆越多）。
     */
    private static void close(SelectionKey key) {
        String peer = "unknown";
        try {
            if (key.channel() instanceof SocketChannel client) {
                peer = String.valueOf(client.getRemoteAddress());   // 关掉之后就拿不到了
            }
        } catch (IOException ignored) {
            // 取不到地址不影响关闭
        }

        key.cancel();
        try {
            key.channel().close();
        } catch (IOException ignored) {
            // 连接已经半死，关闭失败也没法补救，至少不要带崩主循环
        }
        System.out.println("client closed: " + peer);
    }

    /** 每条连接一份：读缓冲 + 待发送队列。连接之间不共享任何可变状态，这是「不串包」的根。 */
    private static final class ClientState {
        /** 复用的读缓冲：读到的内容马上拷进 pending，下一轮 read 可以覆盖它。 */
        final ByteBuffer in = ByteBuffer.allocate(READ_BUFFER_SIZE);
        /** 待发送队列：没写完的字节排在这里，按到达顺序写出去。 */
        final ArrayDeque<ByteBuffer> pending = new ArrayDeque<>();
        /** 待发送字节数，用来做背压判断。 */
        int pendingBytes;
        /** 对端已发 FIN。 */
        boolean readEof;

        void enqueue(ByteBuffer src) {
            ByteBuffer copy = ByteBuffer.allocate(src.remaining());
            copy.put(src);
            copy.flip();
            pending.addLast(copy);
            pendingBytes += copy.capacity();
        }
    }
}
