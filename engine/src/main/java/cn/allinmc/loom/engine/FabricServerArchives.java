package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.FabricServerFiles.failure;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** 独立限制服务端 bundler 与待运行 package 的归档处理。 */
final class FabricServerArchives {
    static final String MANIFEST = "META-INF/MANIFEST.MF";
    static final String MOD_METADATA = "fabric.mod.json";
    static final int MAX_PACKAGE_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ARCHIVE_ENTRIES = 4096;
    private static final int MAX_PACKAGE_ENTRY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 256 * 1024;
    private static final int MAX_NESTED_BYTES = 64 * 1024 * 1024;
    private static final int MAX_BUNDLER_LIBRARIES = 256;
    private static final long MAX_BUNDLER_BYTES = 256L * 1024 * 1024;
    private static final String BUNDLER_MAIN = "net.minecraft.bundler.Main";
    private static final String BUNDLER_MAIN_PATH = "net/minecraft/bundler/Main.class";

    private FabricServerArchives() {
    }

    static void verifyBundler(Path file) {
        try (var zip = new ZipFile(file.toFile())) {
            checkDirectory(zip, "ARTIFACT", "serverJar");
            var manifest = new Manifest(new ByteArrayInputStream(readEntry(zip, MANIFEST, MAX_METADATA_BYTES)));
            if (!BUNDLER_MAIN.equals(manifest.getMainAttributes().getValue("Main-Class"))
                    || !regularEntry(zip, BUNDLER_MAIN_PATH)) {
                throw new IOException("缺少 bundler 的固定入口");
            }
            String versions = readIndex(zip, "META-INF/versions.list");
            String[] version = versions.stripTrailing().split("\t", -1);
            String target = FabricMappingLock.MINECRAFT_VERSION;
            if (version.length != 3 || !target.equals(version[1])
                    || !version[2].equals(target + "/server-" + target + ".jar")) {
                throw new IOException("bundler 的唯一服务器版本声明不符");
            }
            requireDigest(version[0]);
            byte[] nested = readEntry(zip, "META-INF/versions/" + version[2], MAX_NESTED_BYTES);
            if (!version[0].equals(ChecksumVerifier.sha256(nested)) || !containsZipEntry(nested)) {
                throw new IOException("bundler 的内层服务器字节或归档格式不符");
            }
            checkBundlerLibraries(zip, nested.length);
        } catch (IOException | IllegalArgumentException exception) {
            throw failure("ARTIFACT", "serverJar", "官方服务端归档不是精确目标的有效 bundler");
        }
    }

    private static void checkBundlerLibraries(ZipFile zip, long initialSize) throws IOException {
        String index = readIndex(zip, "META-INF/libraries.list").stripTrailing();
        if (index.isEmpty()) {
            return;
        }
        String[] lines = index.split("\r?\n", -1);
        if (lines.length > MAX_BUNDLER_LIBRARIES) {
            throw new IOException("bundler 库声明数量超限");
        }
        var visited = new HashSet<String>();
        var coordinates = new HashSet<String>();
        long total = initialSize;
        for (String line : lines) {
            String[] library = line.split("\t", -1);
            if (library.length != 3 || !library[1].matches("[A-Za-z0-9_.+-]+(?::[A-Za-z0-9_.+-]+){2,3}")
                    || !coordinates.add(library[1]) || !safeEntryName(library[2]) || !visited.add(library[2])
                    || !library[2].endsWith(".jar")) {
                throw new IOException("bundler 的内置库声明无效");
            }
            requireDigest(library[0]);
            var entry = zip.getEntry("META-INF/libraries/" + library[2]);
            if (entry == null || entry.isDirectory() || entry.getSize() <= 0 || entry.getSize() > MAX_NESTED_BYTES) {
                throw new IOException("bundler 缺少对应的内置库");
            }
            total += entry.getSize();
            if (total > MAX_BUNDLER_BYTES) {
                throw new IOException("bundler 内置构件大小超限");
            }
        }
    }

    private static String readIndex(ZipFile zip, String name) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readEntry(zip, name, MAX_METADATA_BYTES))).toString();
    }

    private static void requireDigest(String value) throws IOException {
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IOException("bundler 的内置构件摘要无效");
        }
    }

    private static boolean containsZipEntry(byte[] nested) throws IOException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(nested))) {
            return zip.getNextEntry() != null;
        }
    }

    static Map<String, byte[]> boundedPackageMetadata(byte[] bytes) throws IOException {
        var metadata = new HashMap<String, byte[]>();
        var visited = new HashSet<String>();
        long total = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[8192];
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (visited.size() >= MAX_ARCHIVE_ENTRIES || !visited.add(name) || !safeEntryName(name) || entry.isDirectory()) {
                    throw new IOException("package 归档条目重复、不安全或超过上限");
                }
                boolean keep = MANIFEST.equals(name) || MOD_METADATA.equals(name);
                var captured = keep ? new ByteArrayOutputStream() : null;
                int limit = keep ? MAX_METADATA_BYTES : MAX_PACKAGE_ENTRY_BYTES;
                if (entry.getSize() > limit) {
                    throw new IOException("package 归档条目声明长度超过上限");
                }
                int size = 0;
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    size += count;
                    total += count;
                    if (size > limit || total > MAX_PACKAGE_BYTES) {
                        throw new IOException("package 归档实际展开长度超过上限");
                    }
                    if (captured != null) {
                        captured.write(buffer, 0, count);
                    }
                }
                if (captured != null) {
                    metadata.put(name, captured.toByteArray());
                }
            }
        }
        return metadata;
    }

    static void verifyPackageDirectory(Path file, FabricPackageResult result, Map<String, byte[]> metadata) throws IOException {
        try (var zip = new ZipFile(file.toFile())) {
            var names = checkDirectory(zip, "MOD", "package.jar");
            if (!names.equals(new HashSet<>(result.entryNames())) || !Arrays.equals(metadata.get(MANIFEST),
                    readEntry(zip, MANIFEST, MAX_METADATA_BYTES)) || !Arrays.equals(metadata.get(MOD_METADATA),
                    readEntry(zip, MOD_METADATA, MAX_METADATA_BYTES))) {
                throw new IOException("package 中央目录与已校验条目不一致");
            }
        }
    }

    private static HashSet<String> checkDirectory(ZipFile zip, String code, String field) {
        var names = new HashSet<String>();
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            if (names.size() >= MAX_ARCHIVE_ENTRIES || !safeEntryName(entry.getName()) || !names.add(entry.getName())) {
                throw failure(code, field, "归档中央目录的条目不安全、重复或数量超过上限");
            }
        }
        return names;
    }

    private static boolean regularEntry(ZipFile zip, String name) {
        var entry = zip.getEntry(name);
        return entry != null && !entry.isDirectory() && entry.getSize() > 0;
    }

    private static boolean safeEntryName(String name) {
        if (name.isEmpty() || name.length() > 512 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        String relative = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        return !PathSyntax.hasInvalidSlashSegments(relative);
    }

    private static byte[] readEntry(ZipFile zip, String name, int maxBytes) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > maxBytes) {
            throw new IOException("归档条目缺失或大小不合法");
        }
        try (InputStream input = zip.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length != entry.getSize() || bytes.length > maxBytes) {
                throw new IOException("归档条目实际长度不一致");
            }
            return bytes;
        }
    }
}
