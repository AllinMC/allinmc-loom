package cn.allinmc.loom.gradle.internal.fabric;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FabricRemapArchiveTest {
    @TempDir
    Path workspace;

    @Test
    @DisplayName("重映射归档保留条目内容，忽略原顺序和时间，且不覆盖已有产物")
    void normalizesOrderTimeAndPreservesEntryBytes() throws IOException {
        var sortedNames = List.of("META-INF/MANIFEST.MF", "assets/", "assets/中文+probe[1].txt");
        var reversedNames = List.of(sortedNames.get(2), sortedNames.get(1), sortedNames.get(0));
        Path firstRaw = workspace.resolve("first-raw.jar");
        Path secondRaw = workspace.resolve("second-raw.jar");
        Path firstOutput = workspace.resolve("first.jar");
        Path secondOutput = workspace.resolve("second.jar");
        createRaw(firstRaw, reversedNames, 1700000000000L);
        createRaw(secondRaw, sortedNames, 1710000000000L);

        FabricRemapArchive.normalize(firstRaw, firstOutput);
        FabricRemapArchive.normalize(secondRaw, secondOutput);
        byte[] original = Files.readAllBytes(firstOutput);
        assertArrayEquals(original, Files.readAllBytes(secondOutput), "输入顺序和时间不能改变规范 JAR 的字节");
        try (var zip = new ZipFile(firstOutput.toFile(), StandardCharsets.UTF_8)) {
            assertEquals(sortedNames, zip.stream().map(ZipEntry::getName).toList(), "条目按原名排序");
            for (String name : sortedNames) {
                var entry = zip.getEntry(name);
                assertEquals(0L, entry.getTime(), "条目时间应归零：" + name);
                try (var input = zip.getInputStream(entry)) {
                    assertArrayEquals(bytesOf(name), input.readAllBytes(), "条目内容应保持不变：" + name);
                }
            }
        }
        assertThrows(IOException.class, () -> FabricRemapArchive.normalize(secondRaw, firstOutput),
                "规范化只允许新建暂存归档");
        assertArrayEquals(original, Files.readAllBytes(firstOutput), "首次归档字节不能被覆盖");
    }

    private static void createRaw(Path path, List<String> names, long time) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
            for (String name : names) {
                var entry = new ZipEntry(name);
                entry.setTime(time);
                zip.putNextEntry(entry);
                zip.write(bytesOf(name));
                zip.closeEntry();
            }
        }
    }

    private static byte[] bytesOf(String name) {
        return name.endsWith("/") ? new byte[0] : ("条目内容：" + name).getBytes(StandardCharsets.UTF_8);
    }
}
