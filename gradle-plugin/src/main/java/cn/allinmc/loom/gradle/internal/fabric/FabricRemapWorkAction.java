package cn.allinmc.loom.gradle.internal.fabric;

import static cn.allinmc.loom.engine.FabricArtifactVerifier.sha256;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import net.fabricmc.tinyremapper.OutputConsumerPath;
import net.fabricmc.tinyremapper.TinyRemapper;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/** 在独立 Worker JVM 中执行 Tiny 重映射。 */
public abstract class FabricRemapWorkAction implements WorkAction<FabricRemapWorkAction.Parameters> {
    public interface Parameters extends WorkParameters {
        RegularFileProperty getInput();

        RegularFileProperty getMappings();

        RegularFileProperty getOutput();

        RegularFileProperty getResult();

        Property<Long> getHostPid();

        Property<String> getNamespace();

        ListProperty<String> getClasspath();

        Property<String> getExpectedMappingSha256();
    }

    @Override
    public void execute() {
        Parameters parameters = getParameters();
        Path input = parameters.getInput().getAsFile().get().toPath().toAbsolutePath().normalize();
        Path mappings = parameters.getMappings().getAsFile().get().toPath().toAbsolutePath().normalize();
        Path output = parameters.getOutput().getAsFile().get().toPath().toAbsolutePath().normalize();
        Path result = parameters.getResult().getAsFile().get().toPath().toAbsolutePath().normalize();
        Path staging = null;
        Path rawJar = null;
        Path stagedJar = null;
        Path stagedResult = null;
        boolean outputPublished = false;
        try {
            requireRegular(input, "input");
            requireRegular(mappings, "mappings");
            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS) || Files.exists(result, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("输出已存在");
            }
            String namespace = parameters.getNamespace().get();
            String mappingDigest = sha256(mappings);
            boolean real = parameters.getExpectedMappingSha256().isPresent();
            if (real && (Runtime.version().feature() != 21 || !"intermediary".equals(namespace)
                    || !mappingDigest.equals(parameters.getExpectedMappingSha256().get()))) {
                throw new IOException("正式 remap Worker 的 Java、命名空间或映射摘要不一致");
            }
            List<Path> classpath = parameters.getClasspath().getOrElse(List.of()).stream().map(Path::of).toList();
            Files.createDirectories(output.getParent());
            Files.createDirectories(result.getParent());
            staging = Files.createTempDirectory(output.getParent(), ".fabric-remap-");
            stagedJar = staging.resolve("output.jar");
            rawJar = real ? staging.resolve("raw.jar") : null;
            remapJar(input, mappings, namespace, classpath, real ? rawJar : stagedJar);
            if (!mappingDigest.equals(sha256(mappings))) {
                throw new IOException("Tiny 映射在重映射期间发生变化");
            }
            if (real) {
                // 正式结果绑定的是已关闭的规范归档，不是重映射器写出的原始容器。
                FabricRemapArchive.normalize(rawJar, stagedJar);
            }
            stagedResult = Files.createTempFile(result.getParent(), ".fabric-remap-", ".json");
            writeResult(
                    stagedResult,
                    parameters.getHostPid().get(),
                    ProcessHandle.current().pid(),
                    namespace,
                    sha256(input),
                    mappingDigest,
                    sha256(stagedJar),
                    Files.size(stagedJar));
            Files.move(stagedJar, output);
            outputPublished = true;
            Files.move(stagedResult, result);
        } catch (Exception exception) {
            if (outputPublished) {
                deleteQuietly(output);
            }
            writeFailure(result, parameters.getHostPid().get(), ProcessHandle.current().pid(), exception);
            throw new IllegalStateException("AICL-FABRIC-REMAP-FAILED: 真实 remap Worker 执行失败", exception);
        } finally {
            deleteQuietly(stagedResult);
            deleteQuietly(stagedJar);
            deleteQuietly(rawJar);
            deleteQuietly(staging);
        }
    }

    private static void remapJar(Path input, Path mappings, String namespace, List<Path> classpath, Path output)
            throws IOException {
        int available = Math.max(1, Runtime.getRuntime().availableProcessors());
        int threads = classpath.isEmpty() ? available : Math.min(4, available);
        TinyRemapper remapper = TinyRemapper.newRemapper()
                .withMappings(new FabricTinyMappingProvider(mappings, namespace))
                .threads(threads)
                .build();
        try {
            if (!classpath.isEmpty()) {
                remapper.readClassPath(classpath.toArray(Path[]::new));
            }
            remapper.readInputs(input);
            try (OutputConsumerPath consumer = new OutputConsumerPath(output, true)) {
                remapper.apply(consumer);
                consumer.addNonClassFiles(input);
            }
        } finally {
            remapper.finish();
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // 保留原始重映射诊断。
            }
        }
    }

    private static void requireRegular(Path path, String fieldPath) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(fieldPath + " 必须是普通文件");
        }
    }

    private static void writeResult(
            Path result,
            long hostPid,
            long workerPid,
            String namespace,
            String inputDigest,
            String mappingDigest,
            String outputDigest,
            long outputSize) throws IOException {
        String json = "{"
                + "\"status\":\"COMPLETED\","
                + "\"isolation\":\"PROCESS\","
                + "\"hostPid\":" + hostPid + ","
                + "\"workerPid\":" + workerPid + ","
                + "\"namespace\":\"" + escape(namespace) + "\","
                + "\"toolchainIdentity\":\"tiny-remapper:0.15.0|mapping-io:0.7.1\","
                + "\"inputSha256\":\"" + inputDigest + "\","
                + "\"mappingSha256\":\"" + mappingDigest + "\","
                + "\"outputSha256\":\"" + outputDigest + "\","
                + "\"outputSize\":" + outputSize
                + "}";
        Files.writeString(result, json, StandardCharsets.UTF_8);
    }

    private static void writeFailure(Path result, long hostPid, long workerPid, Exception exception) {
        try {
            Files.createDirectories(Objects.requireNonNull(result.getParent(), "result parent"));
            String message = exception.getClass().getSimpleName();
            Files.writeString(
                    result,
                    "{\"status\":\"FAILED\",\"isolation\":\"PROCESS\",\"hostPid\":" + hostPid
                            + ",\"workerPid\":" + workerPid + ",\"error\":\"" + escape(message) + "\"}",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW);
        } catch (IOException ignored) {
            // 原始 Worker 异常应优先传播，失败结果文件只作辅助证据。
        }
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
