package cn.allinmc.loom.engine;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 由测试启动的受控进程，用于验证跨 JVM 的文件保护。 */
final class MappingLockPublisherProcessHelper {
    private MappingLockPublisherProcessHelper() {
        // 仅通过 main 提供测试进程入口。
    }

    public static void main(String[] arguments) throws Exception {
        Path project = Path.of(arguments[0]);
        Path guard = project.resolve(".gradle/allinmc-loom/lock-publish.guard");
        Files.createDirectories(guard.getParent());
        try (FileChannel channel = FileChannel.open(
                     guard, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             FileLock lock = channel.lock()) {
            System.out.println("READY");
            System.out.flush();
            try (BufferedReader input = new BufferedReader(
                         new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                input.readLine();
            }
        }
    }
}
