package cn.allinmc.loom.engine.internal.fabric.packaging;

import cn.allinmc.loom.engine.FabricPackageEntry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 将已校验、排序的条目与清单编码为确定性 JAR，不访问文件系统。 */
public final class DeterministicJarWriter {
    private static final long FIXED_TIMESTAMP = 0L;

    private DeterministicJarWriter() {
    }

    public static byte[] write(String manifestName, byte[] manifest, List<FabricPackageEntry> entries) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);
            writeEntry(zip, manifestName, manifest);
            for (FabricPackageEntry entry : entries) {
                writeEntry(zip, entry.name(), entry.bytes());
            }
            zip.finish();
        }
        return output.toByteArray();
    }

    private static void writeEntry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(FIXED_TIMESTAMP);
        entry.setMethod(ZipEntry.DEFLATED);
        entry.setExtra(new byte[0]);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }
}
