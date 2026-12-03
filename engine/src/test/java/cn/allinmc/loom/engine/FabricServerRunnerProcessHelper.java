package cn.allinmc.loom.engine;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;

/** 合成进程只实现探针、就绪、回环连接和标准输入停机合同。 */
final class FabricServerRunnerProcessHelper {
    private FabricServerRunnerProcessHelper() {
    }

    public static void main(String[] arguments) throws Exception {
        if (Arrays.equals(arguments, new String[] {"descendant"})) {
            awaitTermination();
            return;
        }
        String mode = Files.readString(Path.of("scenario.txt"));
        Files.writeString(Path.of("root.pid"), Long.toString(ProcessHandle.current().pid()));
        Properties properties = new Properties();
        try (var input = Files.newInputStream(Path.of("server.properties"))) {
            properties.load(input);
        }
        if (!Arrays.equals(arguments, new String[] {"nogui"}) || !"127.0.0.1".equals(properties.getProperty("server-ip"))
                || !"false".equals(properties.getProperty("enable-rcon"))
                || !"false".equals(properties.getProperty("enable-query"))
                || !"false".equals(properties.getProperty("enable-jmx-monitoring"))
                || System.getProperty("java.io.tmpdir").equals(System.getProperty("user.home"))
                || System.getenv("JAVA_TOOL_OPTIONS") != null || System.getenv("JDK_JAVA_OPTIONS") != null
                || System.getenv("_JAVA_OPTIONS") != null || System.getenv("CLASSPATH") != null) {
            System.exit(29);
        }
        switch (mode) {
            case "earlyZero" -> System.exit(0);
            case "earlyNonZero" -> System.exit(19);
            case "stderrFlood" -> {
                for (int index = 0; index < 512; index++) {
                    System.err.println("x".repeat(1000));
                }
                awaitTermination();
            }
            case "longLine" -> {
                System.out.print("x".repeat(5000));
                System.out.flush();
                awaitTermination();
            }
            case "missingSignals" -> awaitTermination();
            default -> serve(mode, Integer.parseInt(properties.getProperty("server-port")));
        }
    }

    private static void serve(String mode, int port) throws Exception {
        if ("descendant".equals(mode)) {
            String launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process descendant = new ProcessBuilder(launcher, "-cp", System.getProperty("java.class.path"),
                    FabricServerRunnerProcessHelper.class.getName(), "descendant").start();
            Files.writeString(Path.of("descendant.pid"), Long.toString(descendant.pid()));
        }
        if ("success".equals(mode)) {
            Thread stderr = new Thread(() -> {
                for (int index = 0; index < 96; index++) {
                    System.err.println("e".repeat(1000));
                }
                System.err.println("标准错误排空完成");
            });
            stderr.start();
            for (int index = 0; index < 96; index++) {
                System.out.println("o".repeat(1000));
            }
            stderr.join();
        }
        if ("foreignListener".equals(mode)) {
            Files.createFile(Path.of("awaiting-listener"));
            while (!Files.exists(Path.of("foreign-port-ready"))) {
                Thread.sleep(10);
            }
        }
        boolean noOwnListener = "noSocket".equals(mode) || "foreignListener".equals(mode);
        try (ServerSocket server = noOwnListener ? null
                : new ServerSocket(port, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
            String nonce = "wrongNonce".equals(mode) ? "previous-attempt" : System.getProperty("aicl.fabric.smoke.nonce");
            String marker = "AICL_SERVER_MOD_INITIALIZED:smoke_probe:" + nonce;
            if ("stderrProbe".equals(mode)) {
                System.err.println(marker);
            } else if ("success".equals(mode)) {
                System.out.println("[main/INFO]: [STDOUT]: " + marker);
            } else {
                System.out.println(marker);
            }
            String ready = "[Server thread/INFO]: Done (0.123s)! For help, type \"help\"";
            System.out.println("partialReady".equals(mode) ? ready + " unexpected-tail" : ready);
            if (server != null) {
                try (Socket accepted = server.accept()) {
                    if (!accepted.getInetAddress().isLoopbackAddress()) {
                        System.exit(31);
                    }
                }
            }
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            if (!"stop".equals(input.readLine())) {
                System.exit(37);
            }
            System.out.println("受控停机已收到");
            if ("stopTimeout".equals(mode)) {
                awaitTermination();
            }
            if ("nonZero".equals(mode)) {
                System.exit(23);
            }
        }
    }

    private static void awaitTermination() throws InterruptedException {
        new CountDownLatch(1).await();
    }
}
