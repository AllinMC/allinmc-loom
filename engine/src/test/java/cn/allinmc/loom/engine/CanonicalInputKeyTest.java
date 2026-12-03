package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HexFormat;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.function.Executable;

@DisplayName("规范化输入键与内容身份")
class CanonicalInputKeyTest {
    private static final int SCHEMA_VERSION = 1;
    private static final String MINECRAFT_CONTENT = "a".repeat(64);
    private static final String LOADER_CONTENT = "b".repeat(64);
    private static final String MAPPING_CONTENT = "c".repeat(64);
    private static final String OVERLAY_JAVA_CONTENT = "d".repeat(64);
    private static final String OVERLAY_RESOURCE_CONTENT = "e".repeat(64);
    private static final String CLASSPATH_JAVA_CONTENT = "f".repeat(64);
    private static final String CLASSPATH_API_CONTENT = "0".repeat(64);
    private static final String COMPILER_CONTENT = "1".repeat(64);
    private static final String PROCESSOR_CONTENT = "2".repeat(64);
    private static final String PROCESSOR_EXTRA_CONTENT = "3".repeat(64);
    private static final String OVERLAY_KEY = "4".repeat(64);
    private static final String COMPILED_CONTENT = "5".repeat(64);
    private static final String REMAPPER_CONTENT = "6".repeat(64);
    private static final String REMAP_MAPPING_KEY = "7".repeat(64);

    private static final String MINECRAFT_GOLDEN =
            "{\"inputs\":{\"artifactType\":\"client\",\"contentSha256\":\""
                    + MINECRAFT_CONTENT
                    + "\",\"coordinate\":\"com.mojang:minecraft:1.21.1\",\"metadata\":{"
                    + "\"gameVersion\":\"1.21.1\",\"releaseChannel\":\"stable\"}},"
                    + "\"kind\":\"minecraft\",\"schemaVersion\":1}";
    private static final String LOADER_GOLDEN =
            "{\"inputs\":{\"contentSha256\":\""
                    + LOADER_CONTENT
                    + "\",\"coordinate\":\"net.fabricmc:fabric-loader\",\"metadata\":{"
                    + "\"loaderFamily\":\"fabric\",\"minecraftVersion\":\"1.21.1\"},"
                    + "\"version\":\"0.16.9\"},\"kind\":\"loader\",\"schemaVersion\":1}";
    private static final String MAPPING_GOLDEN =
            "{\"inputs\":{\"contentSha256\":\""
                    + MAPPING_CONTENT
                    + "\",\"options\":{\"stripSynthetic\":\"true\",\"unmatched\":\"error\"},"
                    + "\"provider\":\"official\",\"sourceNamespace\":\"official\","
                    + "\"targetNamespace\":\"named\",\"transformations\":["
                    + "{\"fromNamespace\":\"official\",\"stepId\":\"tiny-remap\","
                    + "\"toNamespace\":\"intermediary\",\"toolId\":\"tiny-remapper\","
                    + "\"toolVersion\":\"0.10.4\"},"
                    + "{\"fromNamespace\":\"intermediary\",\"stepId\":\"namespace-finalize\","
                    + "\"toNamespace\":\"named\",\"toolId\":\"loom-mappings\","
                    + "\"toolVersion\":\"1.0\"}],\"version\":\"1.21.1\"},"
                    + "\"kind\":\"mapping\",\"schemaVersion\":1}";
    private static final String OVERLAY_GOLDEN =
            "{\"inputs\":{\"entries\":["
                    + "{\"contentSha256\":\""
                    + OVERLAY_JAVA_CONTENT
                    + "\",\"fileType\":\"java\",\"logicalPath\":"
                    + "\"src/main/java/cn/example/Main.java\",\"strategy\":\"replace\"},"
                    + "{\"contentSha256\":\""
                    + OVERLAY_RESOURCE_CONTENT
                    + "\",\"fileType\":\"resource\",\"logicalPath\":"
                    + "\"src/main/resources/assets/example/lang/en_us.json\",\"strategy\":\"merge\"}],"
                    + "\"layerOrder\":[\"shared\",\"minecraft/1.21.1\",\"fabric\"],"
                    + "\"mergeStrategy\":\"last-wins\"},\"kind\":\"overlay\",\"schemaVersion\":1}";
    private static final String COMPILE_GOLDEN =
            "{\"inputs\":{\"arguments\":[\"--release\",\"21\",\"-parameters\"],"
                    + "\"classpath\":["
                    + "{\"contentSha256\":\""
                    + CLASSPATH_JAVA_CONTENT
                    + "\",\"coordinate\":\"net.java:java-base:17\"},"
                    + "{\"contentSha256\":\""
                    + CLASSPATH_API_CONTENT
                    + "\",\"coordinate\":\"com.example:api:1\"}],"
                    + "\"compilerContentSha256\":\""
                    + COMPILER_CONTENT
                    + "\",\"compilerId\":\"javac\",\"compilerVersion\":\"17.0.13\","
                    + "\"overlayKey\":\""
                    + OVERLAY_KEY
                    + "\",\"processors\":["
                    + "{\"contentSha256\":\""
                    + PROCESSOR_CONTENT
                    + "\",\"coordinate\":\"com.example:processor:1\"},"
                    + "{\"contentSha256\":\""
                    + PROCESSOR_EXTRA_CONTENT
                    + "\",\"coordinate\":\"com.example:processor-extra:1\"}],"
                    + "\"release\":21},\"kind\":\"compile\",\"schemaVersion\":1}";
    private static final String REMAP_GOLDEN =
            "{\"inputs\":{\"compiledContentSha256\":\""
                    + COMPILED_CONTENT
                    + "\",\"mappingKey\":\""
                    + REMAP_MAPPING_KEY
                    + "\",\"options\":{\"fixRecords\":\"true\",\"removeUnused\":\"false\"},"
                    + "\"remapperContentSha256\":\""
                    + REMAPPER_CONTENT
                    + "\",\"remapperId\":\"tiny-remapper\","
                    + "\"remapperVersion\":\"0.10.4\"},\"kind\":\"remap\",\"schemaVersion\":1}";

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goldenVectors")
    @DisplayName("六个输入域均输出固定规范字节和小写 SHA-256")
    void sixInputKindsMatchIndependentGoldenBytes(String kind, InputKeyInputs input, String expectedJson) {
        CanonicalInputKey key = InputKeyCodec.encode(SCHEMA_VERSION, input);
        byte[] expectedBytes = expectedJson.getBytes(StandardCharsets.UTF_8);

        assertEquals(SCHEMA_VERSION, key.schemaVersion(), "键须保留规范版本");
        assertEquals(kind, key.kind(), "键须保留分域名称");
        assertArrayEquals(expectedBytes, key.canonicalBytes(), "规范字节须逐字节匹配独立金样");
        assertEquals(independentSha256(expectedBytes), key.sha256(), "摘要须覆盖独立金样字节");
        assertTrue(key.sha256().matches("[0-9a-f]{64}"), "摘要须为小写十六进制 SHA-256");
    }

    @Test
    @DisplayName("调用标识、工作区、时间、进程、机器、locale 和 provenance 变化不改变输入键")
    void invocationAndMachineContextDoNotChangeKey() {
        var first = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput(Map.of(
                "invocationId", "call-a",
                "workspaceUuid", "00000000-0000-0000-0000-000000000001",
                "startedAt", "2026-11-19T10:00:00Z",
                "pid", "101",
                "machine", "builder-a",
                "temporaryRoot", "/tmp/build-a",
                "locale", "en-US",
                "provenance", "report-a")));
        var second = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput(Map.of(
                "invocationId", "call-b",
                "workspaceUuid", "00000000-0000-0000-0000-000000000002",
                "startedAt", "2027-03-04T22:30:00Z",
                "pid", "202",
                "machine", "builder-b",
                "temporaryRoot", "C:/tmp/build-b",
                "locale", "tr-TR",
                "provenance", "report-b")));

        assertArrayEquals(first.canonicalBytes(), second.canonicalBytes(), "非输出身份不得进入规范字节");
        assertEquals(first.sha256(), second.sha256(), "非输出身份不得改变键摘要");
    }

    @Test
    @DisplayName("kind、schema、白名单字段和内容摘要变化均改变输入键")
    void kindSchemaWhitelistedFieldsAndContentDigestChangeKey() {
        var baseline = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput());
        var otherKind = InputKeyCodec.encode(SCHEMA_VERSION, loaderInput());
        var otherSchema = InputKeyCodec.encode(SCHEMA_VERSION + 1, minecraftInput());
        var otherField = InputKeyCodec.encode(SCHEMA_VERSION, new InputKeyInputs.Minecraft(
                "com.mojang:minecraft:1.21.1", "server", MINECRAFT_CONTENT, minecraftMetadata(), Map.of()));
        var otherDigest = InputKeyCodec.encode(SCHEMA_VERSION, new InputKeyInputs.Minecraft(
                "com.mojang:minecraft:1.21.1", "client", LOADER_CONTENT, minecraftMetadata(), Map.of()));

        assertNotEquals(baseline.sha256(), otherKind.sha256(), "不同 kind 不得共享键摘要");
        assertNotEquals(baseline.sha256(), otherSchema.sha256(), "不同 schema 版本不得共享键摘要");
        assertNotEquals(baseline.sha256(), otherField.sha256(), "白名单字段变化必须改变键摘要");
        assertNotEquals(baseline.sha256(), otherDigest.sha256(), "内容摘要变化必须改变键摘要");
    }

    @Test
    @DisplayName("无序 Map 与 Set 重排不改变键")
    void unorderedMapsAndSetsRemainStable() {
        Map<String, String> firstMetadata = new LinkedHashMap<>();
        firstMetadata.put("releaseChannel", "stable");
        firstMetadata.put("gameVersion", "1.21.1");
        Map<String, String> secondMetadata = new LinkedHashMap<>();
        secondMetadata.put("gameVersion", "1.21.1");
        secondMetadata.put("releaseChannel", "stable");
        var firstMinecraft = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput(firstMetadata, Map.of()));
        var secondMinecraft = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput(secondMetadata, Map.of()));

        var firstEntries = new LinkedHashSet<>(List.of(overlayJavaEntry(), overlayResourceEntry()));
        var secondEntries = new LinkedHashSet<>(List.of(overlayResourceEntry(), overlayJavaEntry()));
        var firstOverlay = InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(firstEntries));
        var secondOverlay = InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(secondEntries));

        Map<String, String> firstOptions = new LinkedHashMap<>();
        firstOptions.put("unmatched", "error");
        firstOptions.put("stripSynthetic", "true");
        Map<String, String> secondOptions = new LinkedHashMap<>();
        secondOptions.put("stripSynthetic", "true");
        secondOptions.put("unmatched", "error");
        var firstMapping = InputKeyCodec.encode(SCHEMA_VERSION, mappingInput(mappingSteps(), firstOptions));
        var secondMapping = InputKeyCodec.encode(SCHEMA_VERSION, mappingInput(mappingSteps(), secondOptions));

        assertArrayEquals(firstMinecraft.canonicalBytes(), secondMinecraft.canonicalBytes(), "Map 重排不得改变键字节");
        assertArrayEquals(firstOverlay.canonicalBytes(), secondOverlay.canonicalBytes(), "Set 重排不得改变键字节");
        assertArrayEquals(firstMapping.canonicalBytes(), secondMapping.canonicalBytes(), "选项 Map 重排不得改变键字节");
    }

    @Test
    @DisplayName("classpath、processor、编译参数、转换步骤和层规则均保持有序语义")
    void orderedInputsChangeKeyWhenReordered() {
        var classpath = classpathEntries();
        var processors = processorEntries();
        var arguments = List.of("--release", "21", "-parameters");
        var firstCompile = InputKeyCodec.encode(SCHEMA_VERSION, compileInput(classpath, processors, arguments));
        var reversedClasspath = List.of(classpath.get(1), classpath.get(0));
        var reversedProcessors = List.of(processors.get(1), processors.get(0));
        var reversedArguments = List.of("-parameters", "21", "--release");

        assertNotEquals(firstCompile.sha256(),
                InputKeyCodec.encode(SCHEMA_VERSION, compileInput(reversedClasspath, processors, arguments)).sha256(),
                "classpath 搜索顺序变化必须改变键");
        assertNotEquals(firstCompile.sha256(),
                InputKeyCodec.encode(SCHEMA_VERSION, compileInput(classpath, reversedProcessors, arguments)).sha256(),
                "processor 搜索顺序变化必须改变键");
        assertNotEquals(firstCompile.sha256(),
                InputKeyCodec.encode(SCHEMA_VERSION, compileInput(classpath, processors, reversedArguments)).sha256(),
                "编译参数顺序变化必须改变键");

        var firstMapping = InputKeyCodec.encode(SCHEMA_VERSION, mappingInput(mappingSteps(), mappingOptions()));
        var steps = mappingSteps();
        var reversedSteps = List.of(steps.get(1), steps.get(0));
        assertNotEquals(firstMapping.sha256(),
                InputKeyCodec.encode(SCHEMA_VERSION, mappingInput(reversedSteps, mappingOptions())).sha256(),
                "转换步骤顺序变化必须改变键");

        var firstOverlay = InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(
                new LinkedHashSet<>(List.of(overlayJavaEntry(), overlayResourceEntry())),
                List.of("shared", "minecraft/1.21.1", "fabric")));
        var reversedLayers = InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(
                new LinkedHashSet<>(List.of(overlayJavaEntry(), overlayResourceEntry())),
                List.of("fabric", "minecraft/1.21.1", "shared")));
        assertNotEquals(firstOverlay.sha256(), reversedLayers.sha256(), "层规则顺序变化必须改变键");
    }

    @Test
    @DisplayName("规范字节和摘要访问均采用防御性复制")
    void canonicalBytesAreDefensivelyCopied() {
        CanonicalInputKey key = InputKeyCodec.encode(SCHEMA_VERSION, minecraftInput());
        byte[] expected = key.canonicalBytes();
        String digest = key.sha256();
        byte[] returned = key.canonicalBytes();
        returned[0] ^= 0x01;
        returned[returned.length - 1] ^= 0x01;

        assertArrayEquals(expected, key.canonicalBytes(), "改写返回数组不得污染键内部字节");
        assertEquals(digest, key.sha256(), "改写返回数组不得污染已计算摘要");
        assertFalse(Arrays.equals(returned, key.canonicalBytes()), "返回值应是独立数组副本");
    }

    @Test
    @DisplayName("Unicode、引号、反斜杠和控制字符采用稳定 UTF-8 JSON 转义")
    void unicodeAndControlCharactersUseStableJsonEscaping() {
        String value = "稳定-e\u0301\"\\\b\f\n\r\t\u0001";
        var input = new InputKeyInputs.Minecraft(
                "com.mojang:minecraft:1.21.1", "client", MINECRAFT_CONTENT,
                Map.of("gameVersion", "1.21.1", "releaseChannel", value), Map.of());
        byte[] bytes = InputKeyCodec.encode(SCHEMA_VERSION, input).canonicalBytes();
        String json = new String(bytes, StandardCharsets.UTF_8);

        assertTrue(json.contains("稳定-e\u0301"), "非 ASCII 字符不得被替换或归一化");
        assertTrue(json.contains("\\\""), "引号必须使用 JSON 转义");
        assertTrue(json.contains("\\\\"), "反斜杠必须使用 JSON 转义");
        assertTrue(json.contains("\\b\\f\\n\\r\\t\\u0001"), "控制字符必须使用标准转义");
        assertFalse(json.startsWith("\uFEFF"), "规范字节不得包含 UTF-8 BOM");
        assertFalse(json.endsWith("\n"), "规范字节不得包含尾随换行");
    }

    @Test
    @DisplayName("缺字段、未知不透明参数、绝对路径、.. 和 file URI 均被拒绝")
    void invalidInputsAreRejectedWithStableDiagnostics() {
        assertInvalid("coordinate", () -> InputKeyCodec.encode(SCHEMA_VERSION,
                new InputKeyInputs.Minecraft(null, "client", MINECRAFT_CONTENT, minecraftMetadata(), Map.of())));

        Map<String, String> unknownMetadata = new LinkedHashMap<>(minecraftMetadata());
        unknownMetadata.put("opaqueParameter", "must-not-be-hashed");
        assertInvalid("metadata", () -> InputKeyCodec.encode(SCHEMA_VERSION,
                new InputKeyInputs.Minecraft("com.mojang:minecraft:1.21.1", "client", MINECRAFT_CONTENT,
                        unknownMetadata, Map.of())));

        assertInvalid("logicalPath", () -> InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(
                Set.of(new InputKeyInputs.OverlayEntry(
                        "/synthetic-checkout/src/Main.java", "java", OVERLAY_JAVA_CONTENT, "replace")))));
        assertInvalid("logicalPath", () -> InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(
                Set.of(new InputKeyInputs.OverlayEntry(
                        "src/../Main.java", "java", OVERLAY_JAVA_CONTENT, "replace")))));
        assertInvalid("logicalPath", () -> InputKeyCodec.encode(SCHEMA_VERSION, overlayInput(
                Set.of(new InputKeyInputs.OverlayEntry(
                        "file:///tmp/Main.java", "java", OVERLAY_JAVA_CONTENT, "replace")))));
    }

    @Test
    @DisplayName("计划摘要和 ArtifactDigest 不属于输入键的直接输入类型")
    void planSha256AndArtifactDigestAreNotDirectInputTypes() {
        Object planSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        Object artifactDigest = new Object();
        assertFalse(planSha256 instanceof InputKeyInputs, "planSha256 字符串不得冒充输入投影");
        assertFalse(artifactDigest instanceof InputKeyInputs, "ArtifactDigest 不得冒充输入投影");

        var encodeMethods = Arrays.stream(InputKeyCodec.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("encode"))
                .toList();
        assertTrue(encodeMethods.stream().anyMatch(method -> Arrays.stream(method.getParameterTypes())
                .anyMatch(type -> type == InputKeyInputs.class)), "编码器须接受类型化输入投影");
        assertTrue(encodeMethods.stream().noneMatch(method -> Arrays.stream(method.getParameterTypes())
                .anyMatch(type -> type == String.class || type == Object.class)),
                "编码器不得直接接受 planSha256、ArtifactDigest 或任意不透明对象");
    }

    private static Stream<Arguments> goldenVectors() {
        return Stream.of(
                Arguments.of("minecraft", minecraftInput(), MINECRAFT_GOLDEN),
                Arguments.of("loader", loaderInput(), LOADER_GOLDEN),
                Arguments.of("mapping", mappingInput(mappingSteps(), mappingOptions()), MAPPING_GOLDEN),
                Arguments.of("overlay", overlayInput(new LinkedHashSet<>(List.of(
                        overlayJavaEntry(), overlayResourceEntry()))), OVERLAY_GOLDEN),
                Arguments.of("compile", compileInput(classpathEntries(), processorEntries(),
                        List.of("--release", "21", "-parameters")), COMPILE_GOLDEN),
                Arguments.of("remap", remapInput(), REMAP_GOLDEN));
    }

    private static InputKeyInputs.Minecraft minecraftInput() {
        return minecraftInput(minecraftMetadata(), Map.of());
    }

    private static InputKeyInputs.Minecraft minecraftInput(Map<String, String> provenance) {
        return minecraftInput(minecraftMetadata(), provenance);
    }

    private static InputKeyInputs.Minecraft minecraftInput(
            Map<String, String> metadata, Map<String, String> provenance) {
        return new InputKeyInputs.Minecraft(
                "com.mojang:minecraft:1.21.1", "client", MINECRAFT_CONTENT, metadata, provenance);
    }

    private static Map<String, String> minecraftMetadata() {
        return Map.of("gameVersion", "1.21.1", "releaseChannel", "stable");
    }

    private static InputKeyInputs.Loader loaderInput() {
        return new InputKeyInputs.Loader(
                "net.fabricmc:fabric-loader", "0.16.9", LOADER_CONTENT,
                Map.of("loaderFamily", "fabric", "minecraftVersion", "1.21.1"), Map.of());
    }

    private static InputKeyInputs.Mapping mappingInput(
            List<InputKeyInputs.TransformationStep> transformations,
            Map<String, String> options) {
        return new InputKeyInputs.Mapping(
                "official", "1.21.1", "official", "named", MAPPING_CONTENT,
                transformations, options, Map.of());
    }

    private static List<InputKeyInputs.TransformationStep> mappingSteps() {
        return List.of(
                new InputKeyInputs.TransformationStep(
                        "tiny-remap", "official", "intermediary", "tiny-remapper", "0.10.4"),
                new InputKeyInputs.TransformationStep(
                        "namespace-finalize", "intermediary", "named", "loom-mappings", "1.0"));
    }

    private static Map<String, String> mappingOptions() {
        return Map.of("unmatched", "error", "stripSynthetic", "true");
    }

    private static InputKeyInputs.Overlay overlayInput(Set<InputKeyInputs.OverlayEntry> entries) {
        return overlayInput(entries, List.of("shared", "minecraft/1.21.1", "fabric"));
    }

    private static InputKeyInputs.Overlay overlayInput(
            Set<InputKeyInputs.OverlayEntry> entries, List<String> layerOrder) {
        return new InputKeyInputs.Overlay(entries, layerOrder, "last-wins", Map.of());
    }

    private static InputKeyInputs.OverlayEntry overlayJavaEntry() {
        return new InputKeyInputs.OverlayEntry(
                "src/main/java/cn/example/Main.java", "java", OVERLAY_JAVA_CONTENT, "replace");
    }

    private static InputKeyInputs.OverlayEntry overlayResourceEntry() {
        return new InputKeyInputs.OverlayEntry(
                "src/main/resources/assets/example/lang/en_us.json", "resource",
                OVERLAY_RESOURCE_CONTENT, "merge");
    }

    private static InputKeyInputs.Compile compileInput(
            List<InputKeyInputs.ClasspathEntry> classpath,
            List<InputKeyInputs.ProcessorEntry> processors,
            List<String> arguments) {
        return new InputKeyInputs.Compile(
                OVERLAY_KEY, classpath, processors, "javac", "17.0.13", COMPILER_CONTENT,
                21, arguments, Map.of());
    }

    private static List<InputKeyInputs.ClasspathEntry> classpathEntries() {
        return List.of(
                new InputKeyInputs.ClasspathEntry("net.java:java-base:17", CLASSPATH_JAVA_CONTENT),
                new InputKeyInputs.ClasspathEntry("com.example:api:1", CLASSPATH_API_CONTENT));
    }

    private static List<InputKeyInputs.ProcessorEntry> processorEntries() {
        return List.of(
                new InputKeyInputs.ProcessorEntry("com.example:processor:1", PROCESSOR_CONTENT),
                new InputKeyInputs.ProcessorEntry("com.example:processor-extra:1", PROCESSOR_EXTRA_CONTENT));
    }

    private static InputKeyInputs.Remap remapInput() {
        return new InputKeyInputs.Remap(
                COMPILED_CONTENT, REMAP_MAPPING_KEY, "tiny-remapper", "0.10.4", REMAPPER_CONTENT,
                Map.of("fixRecords", "true", "removeUnused", "false"), Map.of());
    }

    private static void assertInvalid(String fieldFragment, Executable executable) {
        InputKeyException exception = assertThrows(InputKeyException.class, executable, "非法输入必须被拒绝");
        assertEquals("AICL-CACHE-KEY-INVALID", exception.code(), "错误码须稳定且可供机器读取");
        assertTrue(exception.fieldPath().contains(fieldFragment), "诊断须定位到逻辑字段：" + fieldFragment);
    }

    private static String independentSha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("运行时必须提供 SHA-256", exception);
        }
    }
}
