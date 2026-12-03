package cn.allinmc.loom.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MappingModelTest {
    @Test
    @DisplayName("映射请求应复制并稳定排序所有集合字段")
    void mappingRequestCopiesAndSortsCollections() {
        List<String> providers = new ArrayList<>(List.of("zeta", "alpha", "alpha"));
        List<String> capabilities = new ArrayList<>(List.of("zeta-capability", "alpha-capability", "alpha-capability"));
        Map<String, String> options = new LinkedHashMap<>(Map.of("z", "2", "a", "1"));
        MappingRequest request = new MappingRequest(
                new LoomTarget("1.21.1", LoaderId.FABRIC),
                "official",
                "named",
                providers,
                null,
                capabilities,
                options);

        providers.clear();
        capabilities.clear();
        options.clear();

        assertEquals(List.of("alpha", "alpha", "zeta"), request.allowedProviderIds(),
                "provider 列表应按稳定顺序复制并保留重复值");
        assertEquals(List.of("alpha-capability", "alpha-capability", "zeta-capability"), request.requiredCapabilities(),
                "能力列表应按稳定顺序复制并保留重复值");
        assertEquals(List.of("a", "z"), request.options().keySet().stream().toList(),
                "选项键应按稳定顺序复制");
        assertThrows(UnsupportedOperationException.class, () -> request.allowedProviderIds().add("other"),
                "请求集合不应允许调用方修改");
    }

    @Test
    @DisplayName("支持性结果和候选能力应保留重复值且不可修改")
    void modelCollectionsPreserveDuplicatesAndRemainImmutable() {
        MappingSupportResult support = new MappingSupportResult(true, "支持", List.of("zeta", "alpha", "alpha"));
        List<String> evidence = new ArrayList<>(List.of("evidence"));
        ProvenanceRecord provenance = new ProvenanceRecord(
                "fixture", "fixture://fixture/1.0", "2026-01-01T00:00:00Z",
                "revision", "aaaa", "parser", 1, evidence);
        List<String> capabilities = new ArrayList<>(List.of("zeta", "alpha", "alpha"));
        List<MappingTransformationStep> transformationPath = new ArrayList<>();
        MappingCandidate candidate = new MappingCandidate(
                new MappingSelection("fixture", "1.0", "official", "named", "aaaa"),
                "fixture://fixture/1.0", provenance, capabilities, transformationPath, 1);
        MappingResolution resolution = new MappingResolution(candidate, transformationPath);
        evidence.clear();
        capabilities.clear();
        transformationPath.add(new MappingTransformationStep("unused", "official", "named", "tool", "1"));

        assertEquals(List.of("evidence"), provenance.evidence(), "来源证据应复制调用方列表");
        assertEquals(List.of("alpha", "alpha", "zeta"), support.missingCapabilities(),
                "缺失能力列表应保留重复值");
        assertEquals(List.of("alpha", "alpha", "zeta"), candidate.capabilities(),
                "候选能力列表应保留重复值");
        assertTrue(resolution.transformationPath().isEmpty(), "解析结果应复制调用方转换路径");
        assertThrows(UnsupportedOperationException.class, () -> support.missingCapabilities().add("other"),
                "支持性结果集合不应允许调用方修改");
        assertThrows(UnsupportedOperationException.class, () -> candidate.capabilities().add("other"),
                "候选能力集合不应允许调用方修改");
        assertThrows(UnsupportedOperationException.class, () -> provenance.evidence().add("other"),
                "来源证据集合不应允许调用方修改");
        assertThrows(UnsupportedOperationException.class, () -> resolution.transformationPath().add(
                new MappingTransformationStep("other", "official", "named", "tool", "1")),
                "解析路径集合不应允许调用方修改");
    }

    @Test
    @DisplayName("映射模型缺少必填字段应返回请求无效错误")
    void invalidMappingRequestReturnsStructuredError() {
        MappingException exception = assertThrows(
                MappingException.class,
                () -> new MappingRequest(
                        new LoomTarget("1.21.1", LoaderId.FABRIC),
                        " ",
                        "named",
                        List.of(),
                        null,
                        List.of(),
                        Map.of()));

        assertEquals(MappingErrorCode.REQUEST_INVALID, exception.errorCode(), "应返回请求无效错误码");
        assertEquals("sourceNamespace", exception.fieldPath(), "错误应携带字段路径");
        assertTrue(exception.getMessage().startsWith(MappingErrorCode.REQUEST_INVALID.value()),
                "错误消息应以错误码开头");
    }

    @Test
    @DisplayName("非法命名空间和空值应返回请求无效错误")
    void invalidNamespaceAndNullValuesReturnStructuredError() {
        MappingException exception = assertThrows(
                MappingException.class,
                () -> new MappingRequest(
                        new LoomTarget("1.21.1", LoaderId.FABRIC),
                        "official",
                        "named space",
                        List.of(),
                        null,
                        List.of(),
                        Map.of()));

        assertEquals(MappingErrorCode.REQUEST_INVALID, exception.errorCode(), "非法命名空间应返回请求无效错误码");
        assertEquals("targetNamespace", exception.fieldPath(), "非法命名空间应携带字段路径");
        assertTrue(exception.getMessage().startsWith(MappingErrorCode.REQUEST_INVALID.value()),
                "错误消息应以错误码开头");
    }
}
