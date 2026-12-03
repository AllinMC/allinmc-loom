package cn.allinmc.loom.engine;

import static cn.allinmc.loom.engine.BuildDagBuilderFixture.backend;
import static cn.allinmc.loom.engine.BuildDagBuilderFixture.request;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.engine.BuildDagBuilderFixture.Target;
import cn.allinmc.loom.model.BuildNode;
import cn.allinmc.loom.model.BuildPlan;
import cn.allinmc.loom.model.BuildPlanResult;
import cn.allinmc.loom.model.PlannerPolicy;
import cn.allinmc.loom.model.PlannerRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("构建计划的规范字节与调用身份")
class BuildPlanWireTest {
    // 固定值独立取自 Python 标准库对规范正文的计算，不从完整金样中读摘要。
    private static final String EMPTY_SHA256 = "6475ea8b5efbb61f40fb988fb23d5e74083e0ae0289696229ebeb1d16884f558";
    private static final String MIXED_SHA256 = "b1e1635366f4b91b930900395aa90463fe2e1b856b20f28eebc0a7bc8ae75e00";

    @Test
    @DisplayName("空请求仍输出带数据库身份的完整金样，摘要只覆盖内嵌正文")
    void emptyRequestMatchesGoldenBytesAndDigest() throws IOException, NoSuchAlgorithmException {
        BuildPlan plan = build(request(), "wire-empty");
        assertGolden(plan, "build-plan-empty.json", "wire-empty", EMPTY_SHA256);
    }

    @Test
    @DisplayName("双目标金样同时保留已解析的排除项和另一目标的五节点构图")
    void mixedTargetsMatchGoldenBytesAndDigest() throws IOException, NoSuchAlgorithmException {
        BuildPlan plan = build(mixedRequest(), "wire-mixed");
        assertGolden(plan, "build-plan-mixed.json", "wire-mixed", MIXED_SHA256);
    }

    @Test
    @DisplayName("同一双目标请求只改变调用标识时，唯一的字节差异位于外层标识值")
    void changingPlanIdOnlyChangesEnvelope() {
        var input = mixedRequest();
        var first = build(input, "wire-mixed");
        String nextId = "next.2";
        var next = build(input, nextId);

        assertEquals(nextId, next.planId(), "第二次调用须保留自己的标识");
        assertArrayEquals(first.contentBytes(), next.contentBytes(), "不同调用不得改变正文的任何字节");
        assertEquals(first.planSha256(), next.planSha256(), "调用标识不参与正文摘要");
        assertArrayEquals(envelope(first.contentBytes(), nextId, MIXED_SHA256), next.jsonBytes(),
                "第二次完整输出只应替换外层标识");
    }

    @Test
    @DisplayName("改写返回的两个字节数组不会污染后续读取或已计算的摘要")
    void returnedByteArraysCannotModifyPlan() throws IOException {
        var plan = build(request(), "wire-empty");
        var content = plan.contentBytes();
        var before = content.clone();
        Arrays.fill(content, (byte) 0);
        Arrays.fill(plan.jsonBytes(), (byte) 0);

        assertArrayEquals(before, plan.contentBytes(), "调用方改写数组后应仍能读取原正文");
        assertArrayEquals(golden("build-plan-empty.json"), plan.jsonBytes(), "完整输出不得暴露内部数组");
        assertEquals(EMPTY_SHA256, plan.planSha256(), "调用方不能改变计划身份");
    }

    @Test
    @DisplayName("非 ASCII 字符保留原码点，只有引号、反斜杠与控制字符需要转义")
    void unicodeAndControlsPreserveExactWireSpelling() throws NoSuchAlgorithmException {
        String suffix = "\"\\\b\f\n\r\t" + (char) 1;
        var decomposed = withSnapshotId("快照-e\u0301" + suffix);
        var composed = withSnapshotId("快照-é" + suffix);
        String field = "\"snapshotId\":\"快照-e\u0301" + "\\\"" + "\\\\" + "\\b\\f\\n\\r\\t\\u0001\"";

        assertTrue(new String(decomposed.contentBytes(), UTF_8).contains(field), "快照标识须按原 UTF-8 代码点和规范转义输出");
        assertEquals(sha256(decomposed.contentBytes()), decomposed.planSha256(), "摘要须覆盖转义后的正文字节");
        assertNotEquals(decomposed.planSha256(), composed.planSha256(), "分解与预组形式不得归一成同一摘要");
    }

    @Test
    @DisplayName("孤立高低代理项可从转义还原，成对代理项保留原文，三者均不退化为问号")
    void loneSurrogatesAreEscapedButSupplementaryCharacterStaysLiteral() throws IOException {
        var question = withSnapshotId("?");
        var mapper = new ObjectMapper();
        var escapedUnit = Pattern.compile("\"snapshotId\":\"\\\\u[0-9a-fA-F]{4}\"");
        for (String value : List.of("\uD834", "\uDD1E", "\uD834\uDD1E")) {
            var plan = withSnapshotId(value);
            byte[] content = plan.contentBytes();
            String text = new String(content, UTF_8);
            if (value.length() == 1) {
                assertTrue(escapedUnit.matcher(text).find(), "孤立代理项应写为一个四位十六进制转义");
            } else {
                assertTrue(text.contains("\"snapshotId\":\"" + value + "\""), "真正的补充字符须以原文写入 UTF-8 正文");
            }
            assertEquals(value, mapper.readTree(content).at("/database/snapshotId").textValue(), "解码须精确还原输入");
            assertFalse(Arrays.equals(question.contentBytes(), content), "正文字节不得与问号样例相同");
            assertNotEquals(question.planSha256(), plan.planSha256(), "计划摘要不得与问号样例相同");
        }
    }

    @Test
    @DisplayName("请求版本采用 Java 字符串自然序，而非版本数值序或 Unicode 码点序")
    void requestedVersionsUseJavaStringOrder() throws IOException {
        String supplementary = "\uD800\uDC00";
        String privateUse = "\uE000";
        var input = request(new Target(privateUse, null), new Target("1.9", null),
                new Target(supplementary, null), new Target("1.10", null));
        var content = new ObjectMapper().readTree(build(input, "wire-order").contentBytes());
        assertEquals(List.of("1.10", "1.9", supplementary, privateUse),
                content.path("requestedTargets").findValuesAsText("minecraftVersion"), "版本须按 UTF-16 码元比较");
    }

    @ParameterizedTest(name = "[{index}] 合法调用标识应按原值保留")
    @MethodSource("validPlanIds")
    @DisplayName("调用标识允许数字开头、内部标点、UUID 与一到一百二十八位长度")
    void acceptsValidPlanIdBoundaries(String id) {
        assertEquals(id, build(request(), id).planId(), "合法标识的大小写、长度和标点不得改变");
    }

    private static List<String> validPlanIds() {
        return List.of("A", "0", "9aZ._-", "123e4567-e89b-12d3-a456-426614174000", "Z".repeat(128));
    }

    @ParameterizedTest(name = "[{index}] 非法调用标识应产生参数异常")
    @MethodSource("invalidPlanIds")
    @DisplayName("空值、前缀标点、空白、非 ASCII、路径及过长标识不得生成计划")
    void rejectsInvalidPlanIds(String id) {
        assertThrows(IllegalArgumentException.class, () -> BuildPlanBuilder.build(request(), id),
                "非法调用标识不得被截断、去空白或换成自动标识");
    }

    private static List<String> invalidPlanIds() {
        return Arrays.asList(null, "", " a", "a ", "a\n", ".x", "_x", "-x", "x/y", "x\\y", "a:1", "中", "a中", "Z".repeat(129));
    }

    @Test
    @DisplayName("后端声明只在原有边界识别路径，逻辑地址与相对标识继续出现在诊断中")
    void backendDeclarationPathsKeepWireBoundaries() throws IOException {
        List<String> portable = List.of("fixture://provider/name", "pkg/name", "说明Z:\\host", "根:\\host",
                "说明\u00a0/host");
        List<String> machine = List.of("根\u2003/host", "根：../host", "[~\\host", "根=C:\\host", "根:\\\\host",
                "(FiLe:\\host", "scheme:/host");
        var declarations = new java.util.ArrayList<>(portable);
        declarations.addAll(machine);
        var plan = build(request(new Target("1.21.1", backend(false, declarations.toArray(String[]::new)))), "wire-paths");
        var diagnostics = new ObjectMapper().readTree(plan.contentBytes()).path("diagnostics");
        var paths = new java.util.ArrayList<String>();
        for (var diagnostic : diagnostics) {
            paths.add(diagnostic.path("fieldPath").asText());
            if (diagnostic.path("fieldPath").asText().equals("backend.plannedNodeTypes")) {
                assertEquals("后端声明了未知节点类型", diagnostic.path("message").asText());
            }
        }
        assertEquals(machine.size(), paths.stream().filter("backend.plannedNodeTypes"::equals).count());
        for (String declaration : portable) {
            assertTrue(paths.contains("backend.plannedNodeTypes." + declaration), declaration);
        }
    }

    private static PlannerRequest mixedRequest() {
        // 参考按四字节大端长度编码目标元组和节点类型，再在每轮就绪节点中取最小 ID。
        // 复用构图夹具的决策：其简写来源地址在 FR-06B 投影中不保留来源和转换链。
        return request(new Target("1.21.1", backend(false, "PREPARE_DEVELOPMENT_CLASSPATH", "compile")),
                new Target("1.20.1", backend(true)));
    }

    private static BuildPlan withSnapshotId(String snapshotId) {
        var facts = BuildDagBuilderFixture.INPUTS;
        var db = new BuildNode.Database(facts.database().schema(), snapshotId, facts.database().contentSha256());
        var changed = new BuildNode.Inputs(db, facts.overlaySha256(), facts.javaRequirements(), facts.javaAvailability());
        return build(request(changed, PlannerPolicy.defaultPolicy()), "wire-text");
    }

    private static BuildPlan build(PlannerRequest request, String id) {
        return assertInstanceOf(BuildPlanResult.Success.class, BuildPlanBuilder.build(request, id),
                "合法请求应返回成功计划").plan();
    }

    private static void assertGolden(BuildPlan plan, String file, String id, String digest)
            throws IOException, NoSuchAlgorithmException {
        assertEquals(id, plan.planId(), "调用标识须原样保留");
        assertEquals(digest, plan.planSha256(), "正文摘要须与独立固定值相同");
        assertEquals(digest, sha256(plan.contentBytes()), "对返回的正文字节独立散列应得到固定摘要");
        assertArrayEquals(golden(file), plan.jsonBytes(), "完整输出须逐字节匹配金样，包括键序与文件结尾");
        assertArrayEquals(envelope(plan.contentBytes(), id, digest), plan.jsonBytes(),
                "完整输出须原样嵌入返回的正文字节，而非字符串或另一种排版");
    }

    private static byte[] envelope(byte[] content, String id, String digest) {
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes("{\"content\":".getBytes(UTF_8));
        bytes.writeBytes(content);
        bytes.writeBytes((",\"planId\":\"" + id + "\",\"planSha256\":\"" + digest + "\"}").getBytes(UTF_8));
        return bytes.toByteArray();
    }

    private static byte[] golden(String name) throws IOException {
        try (var stream = BuildPlanWireTest.class.getResourceAsStream("/golden/" + name)) {
            assertNotNull(stream, "缺少黄金夹具：" + name);
            return stream.readAllBytes();
        }
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
