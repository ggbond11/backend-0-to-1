import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * W6 配套的 Echo 客户端：标准输入读一行 → 发一行 → 收一行 → 打印。
 * 直接复用 W5 的客户端，方便阻塞版和 NIO 版用同一套断言。
 */
public class EchoClient {

    private static final int DEFAULT_PORT = 9000;

    public static void main(String[] args) {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_PORT;

        try (Socket socket = new Socket(host, port);
             BufferedReader stdin = new BufferedReader(new InputStreamReader(
                     System.in, StandardCharsets.UTF_8));
             BufferedReader in = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

            // 只在交互终端打印提示：被管道调用时 stdout 只留回显内容，方便脚本断言。
            if (System.console() != null) {
                System.out.println("已连接 " + host + ":" + port + "（输入一行回车发送，Ctrl-D 退出）");
            }

            String line;
            while ((line = stdin.readLine()) != null) {
                out.println(line);          // println 会补 \n，服务端 readLine 才能返回
                String response = in.readLine();
                if (response == null) {
                    System.out.println("服务端已关闭连接");
                    break;
                }
                System.out.println(response);
            }
        } catch (ConnectException e) {
            // 端口没人监听时给一句人话，而不是一整片堆栈。
            System.err.println("连接失败：" + host + ":" + port + " 没有服务端在监听");
            System.exit(1);
        } catch (IOException e) {
            System.err.println("连接中断：" + e.getMessage());
            System.exit(1);
        }
    }
}
