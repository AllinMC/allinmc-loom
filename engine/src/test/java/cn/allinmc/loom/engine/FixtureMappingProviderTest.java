package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.api.MappingProvider;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.MappingCandidate;
import cn.allinmc.loom.model.MappingErrorCode;
import cn.allinmc.loom.model.MappingException;
import cn.allinmc.loom.model.MappingRequest;
import cn.allinmc.loom.model.MappingResolution;
import cn.allinmc.loom.model.MappingSelection;
import cn.allinmc.loom.model.MappingSupportResult;
import cn.allinmc.loom.model.MappingTransformationStep;
import cn.allinmc.loom.model.ProvenanceRecord;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FixtureMappingProviderTest {
    @Test
    @DisplayName("支持请求应返回稳定的 fixture 解析结果")
    void supportedRequestResolvesFixture() {
        MappingProvider provider = new FixtureMappingProvider("test-fixture", Set.of(target()), List.of(candidate("1.0")));
        MappingSupportResult support = provider.supports(request(List.of("test-fixture"), List.of("tiny"), null));

        assertTrue(support.supported(), "匹配的 fixture 请求应被支持");
        MappingResolution resolution = provider.resolve(request(List.of("test-fixture"), List.of("tiny"), null));
        assertEquals("1.0", resolution.candidate().selection().mappingVersion(), "应返回匹配版本");
        assertEquals(List.of("official"),
                resolution.transformationPath().stream().map(MappingTransformationStep::fromNamespace).toList(),
                "解析结果应保留转换路径顺序");
    }

    @Test
    @DisplayName("多个匹配候选不得由 fixture 提供方自动选择")
    void multipleMatchingCandidatesAreNotSelected() {
        MappingCandidate first = candidate("1.0");
        MappingCandidate second = new MappingCandidate(
                new MappingSelection("test-fixture", "2.0", "official", "named", "bbbb"),
                "fixture://test-fixture/2.0",
                provenance("2.0"),
                List.of("tiny"),
                List.of(new MappingTransformationStep("official-to-named", "official", "named", "fixture-tool", "1")),
                20);
        FixtureMappingProvider provider = new FixtureMappingProvider(
                "test-fixture", Set.of(target()), List.of(first, second));
        MappingRequest request = request(List.of("test-fixture"), List.of("tiny"), null);

        MappingSupportResult support = provider.supports(request);
        assertFalse(support.supported(), "多个匹配候选应交由上层解析器选择");
        assertTrue(support.reason().contains("多个匹配"), "多候选原因应稳定且使用中文");
        MappingException exception = assertThrows(MappingException.class, () -> provider.resolve(request));
        assertEquals(MappingErrorCode.NOT_SUPPORTED, exception.errorCode(), "多候选应返回不支持错误码");
    }

    @Test
    @DisplayName("不支持请求应返回结构化拒绝结果")
    void unsupportedRequestReturnsReason() {
        FixtureMappingProvider provider = new FixtureMappingProvider("test-fixture", Set.of(target()), List.of(candidate("1.0")));
        MappingSupportResult result = provider.supports(request(List.of("other"), List.of("tiny"), null));

        assertFalse(result.supported(), "未允许 provider 不应被支持");
        assertTrue(result.reason().contains("provider"), "拒绝原因应说明 provider 限制");
        MappingException exception = assertThrows(
                MappingException.class,
                () -> provider.resolve(request(List.of("other"), List.of("tiny"), null)));
        assertEquals(MappingErrorCode.NOT_SUPPORTED, exception.errorCode(), "解析拒绝应返回不支持错误码");

        MappingProvider emptyProvider = new FixtureMappingProvider("test-fixture", Set.of(target()), List.of());
        MappingException emptyException = assertThrows(
                MappingException.class,
                () -> emptyProvider.resolve(request(List.of("other"), List.of("tiny"), null)));
        assertEquals(MappingErrorCode.NOT_SUPPORTED, emptyException.errorCode(),
                "请求级不支持即使没有候选也应返回不支持错误码");
    }

    @Test
    @DisplayName("没有 fixture 候选时应返回未找到错误")
    void missingCandidateReturnsNotFound() {
        FixtureMappingProvider provider = new FixtureMappingProvider("test-fixture", Set.of(target()), List.of());
        MappingSupportResult support = provider.supports(request(List.of("test-fixture"), List.of(), null));

        assertFalse(support.supported(), "没有候选时不应报告支持");
        assertTrue(support.reason().contains("没有匹配"), "没有候选时应给出稳定中文原因");
        MappingException exception = assertThrows(
                MappingException.class,
                () -> provider.resolve(request(List.of("test-fixture"), List.of(), null)));
        assertEquals(MappingErrorCode.NOT_FOUND, exception.errorCode(), "没有候选时应返回未找到错误码");
        assertTrue(exception.getMessage().startsWith(MappingErrorCode.NOT_FOUND.value()), "错误消息应以错误码开头");
    }

    @Test
    @DisplayName("命名空间没有匹配候选时应返回未找到")
    void namespaceMismatchReturnsNotFound() {
        FixtureMappingProvider provider = new FixtureMappingProvider(
                "test-fixture", Set.of(target()), List.of(candidate("1.0")));
        MappingRequest request = new MappingRequest(
                target(), "official", "intermediary", List.of("test-fixture"), null, List.of(), Map.of());

        MappingSupportResult support = provider.supports(request);
        assertFalse(support.supported(), "命名空间不匹配时不应报告支持");
        MappingException exception = assertThrows(MappingException.class, () -> provider.resolve(request));
        assertEquals(MappingErrorCode.NOT_FOUND, exception.errorCode(), "命名空间无匹配候选时应返回未找到错误码");
    }

    @Test
    @DisplayName("锁定身份不匹配时不得回退到其他候选")
    void lockedSelectionMismatchIsRejected() {
        MappingProvider provider = new FixtureMappingProvider("test-fixture", Set.of(target()), List.of(candidate("1.0")));
        MappingSelection locked = new MappingSelection("test-fixture", "2.0", "official", "named", "bbbb");
        MappingException exception = assertThrows(
                MappingException.class,
                () -> provider.resolve(request(List.of("test-fixture"), List.of(), locked)));

        assertEquals(MappingErrorCode.NOT_SUPPORTED, exception.errorCode(), "锁定不匹配不得回退");
        assertEquals("lockedSelection", exception.fieldPath(), "锁定不匹配应携带字段路径");
    }

    @Test
    @DisplayName("候选声明顺序变化不应改变 canonical bytes 且不得泄露机器标识")
    void candidateOrderProducesStablePortableBytes() {
        MappingCandidate first = candidate("1.0");
        MappingCandidate second = new MappingCandidate(
                new MappingSelection("test-fixture", "0.9", "official", "named", "aaaa"),
                "fixture://test-fixture/older",
                provenance("older"),
                List.of("tiny"),
                List.of(),
                1);
        MappingRequest request = request(List.of("test-fixture"), List.of(), first.selection());
        MappingResolution firstResolution = new FixtureMappingProvider(
                "test-fixture", Set.of(target()), List.of(first, second)).resolve(request);
        MappingResolution secondResolution = new FixtureMappingProvider(
                "test-fixture", Set.of(target()), List.of(second, first)).resolve(request);

        assertArrayEquals(
                MappingResolutionSerializer.canonicalBytes(firstResolution),
                MappingResolutionSerializer.canonicalBytes(secondResolution),
                "候选声明顺序变化不应改变 canonical bytes");
        String canonical = new String(MappingResolutionSerializer.canonicalBytes(firstResolution));
        assertFalse(canonical.contains("/home/"), "canonical bytes 不应包含机器绝对路径");
        assertFalse(canonical.contains("workspace-"), "canonical bytes 不应包含随机工作区标识");
        assertFalse(canonical.contains("generatedAt"), "canonical bytes 不应包含当前时间字段");
        assertTrue(canonical.indexOf("\"providerId\"") < canonical.indexOf("\"mappingVersion\""),
                "canonical 顶层字段应按固定顺序输出");
        assertTrue(canonical.indexOf("\"mappingVersion\"") < canonical.indexOf("\"sourceNamespace\""),
                "canonical 顶层字段应按固定顺序输出");
        assertTrue(canonical.contains("\"capabilities\":[\"tiny\"]"),
                "canonical 能力序列化应保持稳定");
        assertTrue(canonical.contains("\"evidence\":[\"fixture\"]"),
                "canonical evidence 序列化应保持稳定");
    }

    private static MappingRequest request(List<String> providers, List<String> capabilities, MappingSelection locked) {
        return new MappingRequest(target(), "official", "named", providers, locked, capabilities, Map.of());
    }

    private static MappingCandidate candidate(String version) {
        return new MappingCandidate(
                new MappingSelection("test-fixture", version, "official", "named", version.equals("1.0") ? "aaaa" : "bbbb"),
                "fixture://test-fixture/" + version,
                provenance(version),
                List.of("tiny"),
                List.of(new MappingTransformationStep("official-to-named", "official", "named", "fixture-tool", "1")),
                10);
    }

    private static ProvenanceRecord provenance(String version) {
        return new ProvenanceRecord("fixture", "fixture://test-fixture/" + version, "2026-01-01T00:00:00Z",
                "fixture-revision", version.equals("1.0") ? "aaaa" : "bbbb", "fixture-parser", 1, List.of("fixture"));
    }

    private static LoomTarget target() {
        return new LoomTarget("1.21.1", LoaderId.FABRIC);
    }
}
