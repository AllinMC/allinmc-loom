package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.path.PathSyntax;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 在内存中验证非分卷、非 ZIP64 映射归档，只保留协议指定的 Tiny 条目。 */
final class FabricMappingArchive {
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_ENTRY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_UNCOMPRESSED_BYTES = 32 * 1024 * 1024;
    private static final int LOCAL_HEADER = 0x04034b50;
    private static final int DIRECTORY_HEADER = 0x02014b50;
    private static final int DIRECTORY_END = 0x06054b50;
    private static final int DESCRIPTOR = 0x08074b50;
    private static final int DESCRIPTOR_FLAG = 1 << 3;
    private static final byte[] HEADER = ("tiny\t2\t0\t" + FabricMappingLock.SOURCE_NAMESPACE + "\t"
            + FabricMappingLock.TARGET_NAMESPACE).getBytes(StandardCharsets.US_ASCII);

    private FabricMappingArchive() {
    }

    static byte[] readTiny(byte[] archive) {
        byte[] tiny;
        try {
            var data = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
            int centralEnd = endOffset(data);
            int centralStart = centralStart(data, centralEnd);
            var entries = centralEntries(data, centralStart, centralEnd, u16(data, centralEnd + 10));
            checkLocalLayout(data, entries, centralStart);
            tiny = inflateEntries(archive, entries);
        } catch (IOException | IllegalArgumentException exception) {
            throw invalidArchive("映射归档的目录、条目或压缩数据无效");
        }
        if (!hasTinyHeader(tiny)) {
            throw FabricMappingLock.invalid("/archiveEntry", "映射必须含有 official 到 intermediary 的精确 Tiny v2 头");
        }
        return tiny;
    }

    private static int endOffset(ByteBuffer data) {
        // 流式 ZIP 读取器不会验证中央目录，必须额外检查 EOCD 及其声明的布局。
        int lastStart = data.limit() - 22;
        int firstStart = Math.max(0, lastStart - 65535);
        for (int pos = lastStart; pos >= firstStart; pos--) {
            if (data.getInt(pos) == DIRECTORY_END && pos + 22 + u16(data, pos + 20) == data.limit()) {
                return pos;
            }
        }
        throw invalidArchive("映射归档缺少完整的 ZIP 目录结尾");
    }

    private static int centralStart(ByteBuffer data, int end) {
        int count = u16(data, end + 10);
        long size = u32(data, end + 12);
        long start = u32(data, end + 16);
        if (u16(data, end + 4) != 0 || u16(data, end + 6) != 0 || u16(data, end + 8) != count
                || count == 0 || count > MAX_ENTRIES || size < count * 46L || start + size != end) {
            throw invalidArchive("映射归档的中央目录大小或条目数非法");
        }
        return (int) start;
    }

    private static List<Entry> centralEntries(ByteBuffer data, int start, int end, int count) throws IOException {
        var entries = new ArrayList<Entry>(count);
        var names = new HashSet<String>();
        int pos = start;
        long total = 0;
        for (int index = 0; index < count; index++) {
            if (end - pos < 46 || data.getInt(pos) != DIRECTORY_HEADER) {
                throw invalidArchive("映射归档的中央目录条目不完整");
            }
            int flags = u16(data, pos + 8);
            int method = u16(data, pos + 10);
            long compressed = u32(data, pos + 20);
            long size = u32(data, pos + 24);
            int nameLength = u16(data, pos + 28);
            long offset = u32(data, pos + 42);
            int next = pos + 46 + nameLength + u16(data, pos + 30) + u16(data, pos + 32);
            total += size;
            if (nameLength == 0 || nameLength > 1024 || next > end || u16(data, pos + 34) != 0
                    || offset > start - 30 || compressed > start || size > MAX_ENTRY_BYTES
                    || total > MAX_UNCOMPRESSED_BYTES || (flags & ~0x080e) != 0
                    || (method != ZipEntry.STORED && method != ZipEntry.DEFLATED)) {
                throw invalidArchive("映射归档的条目标志、长度或数量非法");
            }
            var encodedName = Arrays.copyOfRange(data.array(), pos + 46, pos + 46 + nameLength);
            String name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(encodedName)).toString();
            if (!validName(name) || !names.add(name) || (name.endsWith("/") && size != 0)) {
                throw invalidArchive("映射归档含有非法、重复或非空目录条目");
            }
            entries.add(new Entry(name, encodedName, (int) offset, flags, method, compressed, size,
                    u32(data, pos + 16)));
            pos = next;
        }
        if (pos != end) {
            throw invalidArchive("映射归档的中央目录包含未声明字节");
        }
        entries.sort(Comparator.comparingInt(Entry::offset));
        return entries;
    }

    private static boolean validName(String name) {
        if (name.isEmpty() || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        var path = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        return !PathSyntax.hasInvalidSlashSegments(path);
    }

    private static void checkLocalLayout(ByteBuffer data, List<Entry> entries, int centralStart) {
        int expectedOffset = 0;
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            int offset = entry.offset();
            int nameLength = u16(data, offset + 26);
            int next = index + 1 < entries.size() ? entries.get(index + 1).offset() : centralStart;
            long end = offset + 30L + nameLength + u16(data, offset + 28) + entry.compressed();
            if (offset != expectedOffset || data.getInt(offset) != LOCAL_HEADER || end > next
                    || u16(data, offset + 6) != entry.flags() || u16(data, offset + 8) != entry.method()
                    || nameLength != entry.encodedName().length
                    || !Arrays.equals(data.array(), offset + 30, offset + 30 + nameLength,
                            entry.encodedName(), 0, nameLength)) {
                throw invalidArchive("映射归档本地条目与中央目录不一致");
            }
            if ((entry.flags() & DESCRIPTOR_FLAG) == 0) {
                if (next != end || !matchesFacts(data, offset + 14, entry, false)) {
                    throw invalidArchive("映射归档本地条目缺失或大小不匹配");
                }
            } else if (!matchesFacts(data, offset + 14, entry, true)
                    || !matchesDescriptor(data, (int) end, next, entry)) {
                throw invalidArchive("映射归档的数据描述符与中央目录不一致");
            }
            expectedOffset = next;
        }
    }

    private static boolean matchesDescriptor(ByteBuffer data, int end, int next, Entry entry) {
        return (next - end == 12 && matchesFacts(data, end, entry, false))
                || (next - end == 16 && data.getInt(end) == DESCRIPTOR && matchesFacts(data, end + 4, entry, false));
    }

    private static boolean matchesFacts(ByteBuffer data, int pos, Entry entry, boolean allowZeros) {
        long crc = u32(data, pos);
        long compressed = u32(data, pos + 4);
        long size = u32(data, pos + 8);
        return (allowZeros && crc == 0 && compressed == 0 && size == 0)
                || (crc == entry.crc() && compressed == entry.compressed() && size == entry.size());
    }

    private static byte[] inflateEntries(byte[] archive, List<Entry> entries) throws IOException {
        byte[] tiny = null;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            for (Entry entry : entries) {
                ZipEntry local = zip.getNextEntry();
                if (local == null || !local.getName().equals(entry.name())) {
                    throw invalidArchive("映射归档的实际条目与中央目录不一致");
                }
                boolean retain = FabricMappingLock.ARCHIVE_ENTRY.equals(entry.name());
                if (retain) {
                    tiny = new byte[(int) entry.size()];
                }
                var crc = new CRC32();
                int actual = 0;
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    if (actual + read > entry.size()) {
                        throw invalidArchive("映射归档的实际解压大小超过声明");
                    }
                    if (retain) {
                        System.arraycopy(buffer, 0, tiny, actual, read);
                    }
                    crc.update(buffer, 0, read);
                    actual += read;
                }
                if (actual != entry.size() || crc.getValue() != entry.crc()
                        || local.getCompressedSize() != entry.compressed()) {
                    throw invalidArchive("映射归档的实际长度或 CRC 与目录不一致");
                }
            }
            if (zip.getNextEntry() != null || tiny == null) {
                throw invalidArchive("映射归档缺少固定 Tiny 条目或含有未声明条目");
            }
        }
        return tiny;
    }

    private static boolean hasTinyHeader(byte[] tiny) {
        return tiny.length > HEADER.length && Arrays.equals(tiny, 0, HEADER.length, HEADER, 0, HEADER.length)
                && (tiny[HEADER.length] == '\n' || (tiny.length > HEADER.length + 1
                        && tiny[HEADER.length] == '\r' && tiny[HEADER.length + 1] == '\n'));
    }

    private static int u16(ByteBuffer data, int offset) {
        return Short.toUnsignedInt(data.getShort(offset));
    }

    private static long u32(ByteBuffer data, int offset) {
        return Integer.toUnsignedLong(data.getInt(offset));
    }

    private static FabricExecutionException invalidArchive(String message) {
        return FabricMappingLock.invalid("/archiveEntry", message);
    }

    private record Entry(String name, byte[] encodedName, int offset, int flags, int method, long compressed,
            long size, long crc) {
    }
}
