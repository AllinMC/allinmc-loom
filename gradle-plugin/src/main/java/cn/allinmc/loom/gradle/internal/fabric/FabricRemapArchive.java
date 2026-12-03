package cn.allinmc.loom.gradle.internal.fabric;

import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_ENTRIES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_ENTRY_BYTES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_FACT_BYTES;
import static cn.allinmc.loom.gradle.internal.fabric.FabricArchiveLimits.MAX_JAR_BYTES;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** 在本次调用的暂存目录内重建正式重映射归档，不改变条目内容。 */
public final class FabricRemapArchive {
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final int BUFFER_BYTES = 8192;
    private static final int COMPRESSION_LEVEL = 6;

    private FabricRemapArchive() {
    }

    public static void normalize(Path rawJar, Path stagedJar) throws IOException {
        var attributes = Files.readAttributes(rawJar, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        long rawSize = attributes.size();
        if (!attributes.isRegularFile() || rawSize <= 0 || rawSize > MAX_JAR_BYTES) {
            throw new IOException("原始重映射 JAR 必须是限额内的非空普通文件");
        }
        try (var raw = new ZipFile(rawJar.toFile(), StandardCharsets.UTF_8)) {
            int entryCount = raw.size();
            if (entryCount <= 0 || entryCount > MAX_ENTRIES) {
                throw new IOException("重映射 JAR 条目数不在限额内");
            }
            // 排序时只保留原条目名称，不累积原有扩展字段或条目内容。
            var names = new TreeSet<String>();
            var entries = raw.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.isEmpty() || !names.add(name)) {
                    throw new IOException("重映射 JAR 条目名称为空或重复");
                }
            }
            byte[] buffer = new byte[BUFFER_BYTES];
            long expanded = 0;
            try (var limited = new BoundedOutputStream(Files.newOutputStream(
                            stagedJar, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
                    var staged = new ZipOutputStream(limited, StandardCharsets.UTF_8)) {
                staged.setLevel(COMPRESSION_LEVEL);
                for (String name : names) {
                    expanded += copyEntry(raw, rawSize, name, staged, buffer, MAX_JAR_BYTES - expanded);
                }
            }
        }
    }

    private static long copyEntry(
            ZipFile raw, long rawSize, String name, ZipOutputStream staged, byte[] buffer, long remaining)
            throws IOException {
        ZipEntry source = raw.getEntry(name);
        long declared = source.getSize();
        long compressed = source.getCompressedSize();
        int limit = MANIFEST.equals(name) ? MAX_FACT_BYTES : MAX_ENTRY_BYTES;
        if (declared < 0 || declared > limit || declared > remaining || source.getCrc() < 0
                || compressed < 0 || compressed > rawSize
                || (source.getMethod() == ZipEntry.STORED && compressed != declared)
                || (source.isDirectory() && declared != 0)) {
            throw new IOException("重映射 JAR 条目声明无效或超限");
        }

        ZipEntry target = new ZipEntry(name);
        target.setTime(0L);
        target.setMethod(ZipEntry.DEFLATED);
        staged.putNextEntry(target);
        var crc = new CRC32();
        long actual = 0;
        try (var input = raw.getInputStream(source)) {
            int count;
            // 已读满声明长度时再探测一个字节，超限数据不写入暂存归档。
            while ((count = input.read(buffer, 0, (int) Math.min(buffer.length, declared - actual + 1))) != -1) {
                actual += count;
                if (actual > declared) {
                    throw new IOException("重映射 JAR 条目超过声明长度");
                }
                crc.update(buffer, 0, count);
                staged.write(buffer, 0, count);
            }
        }
        if (actual != declared || crc.getValue() != source.getCrc()) {
            throw new IOException("重映射 JAR 条目实际长度或 CRC 不匹配");
        }
        staged.closeEntry();
        return actual;
    }

    private static final class BoundedOutputStream extends FilterOutputStream {
        private int remaining = MAX_JAR_BYTES;

        private BoundedOutputStream(OutputStream output) {
            super(new BufferedOutputStream(output, BUFFER_BYTES));
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            reserve(length);
            out.write(bytes, offset, length);
        }

        private void reserve(int length) throws IOException {
            if (length > remaining) {
                throw new IOException("规范化重映射 JAR 归档长度超限");
            }
            remaining -= length;
        }
    }
}
