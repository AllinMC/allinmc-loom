package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.OverlayCandidate;
import cn.allinmc.loom.model.OverlayErrorCode;
import cn.allinmc.loom.model.OverlayException;
import cn.allinmc.loom.model.OverlayManifest;
import cn.allinmc.loom.model.OverlayRequest;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceRoot;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SourceOverlayResolverTest {
    @Test
    @DisplayName("exact target、Loader、版本族、shared 应按优先级选择并记录 shadowed")
    void prioritySelectsMostSpecificCandidate(@TempDir Path directory) throws IOException {
        Path shared = root(directory, "shared", "src/Foo.java", "class Foo {}");
        Path version = root(directory, "version", "src/Foo.java", "class Foo {}");
        Path loader = root(directory, "loader", "src/Foo.java", "class Foo {}");
        Path target = root(directory, "target", "src/Foo.java", "class Foo {}");

        OverlayManifest manifest = resolve(List.of(
                root(SourceLayer.SHARED, "shared", "shared:0", shared),
                root(SourceLayer.VERSION_FAMILY, "1.21", "version-family:1.21", version),
                root(SourceLayer.LOADER, "fabric", "loader:fabric", loader),
                root(SourceLayer.TARGET, "fabric-1.21.1", "target:fabric-1.21.1", target)));

        assertEquals(SourceLayer.TARGET, manifest.selected().get(0).layer(), "应选择最高优先级目标");
        assertEquals(3, manifest.shadowed().size(), "低优先级候选应进入 shadowed");
        assertEquals(List.of(SourceLayer.TARGET, SourceLayer.LOADER, SourceLayer.VERSION_FAMILY, SourceLayer.SHARED),
                manifest.layerOrder(), "manifest 应记录固定层顺序");
        assertThrows(UnsupportedOperationException.class, () -> manifest.layerOrder().add(SourceLayer.SHARED));
    }

    @Test
    @DisplayName("同层重复逻辑路径应失败并携带结构化上下文")
    void sameLayerDuplicateFails(@TempDir Path directory) throws IOException {
        Path first = root(directory, "first", "src/Foo.java", "class Foo {}");
        Path second = root(directory, "second", "src/Foo.java", "class Foo {}");

        OverlayException exception = assertThrows(
                OverlayException.class,
                () -> resolve(List.of(
                        root(SourceLayer.SHARED, "shared", "shared:0", first),
                        root(SourceLayer.SHARED, "shared", "shared:1", second))));

        assertEquals(OverlayErrorCode.DUPLICATE, exception.errorCode(), "应返回同层重复错误码");
        assertEquals(SourceLayer.SHARED, exception.layer());
        assertEquals("shared:0", exception.rootIdentity());
        assertEquals("src/Foo.java", exception.logicalPath());
    }

    @Test
    @DisplayName("FQCN 按逻辑路径推导，不扫描 package 文本")
    void fqcnUsesLogicalPath(@TempDir Path directory) throws IOException {
        Path root = directory.resolve("root");
        Files.createDirectories(root.resolve("a"));
        Files.createDirectories(root.resolve("b"));
        Files.writeString(root.resolve("a/Foo.java"), "package same; class Foo {}\n");
        Files.writeString(root.resolve("b/Foo.java"), "package same; class Foo {}\n");

        OverlayManifest manifest = resolve(List.of(root(SourceLayer.SHARED, "shared", "shared:0", root)));

        assertEquals("a.Foo", manifest.selected().get(0).fqcn(), "FQCN 应来自规范化逻辑路径");
        assertEquals("b.Foo", manifest.selected().get(1).fqcn(), "FQCN 应来自规范化逻辑路径");
    }

    @Test
    @DisplayName("候选模型校验仍应拒绝不同逻辑路径的相同 FQCN")
    void fqcnCandidateValidationFails(@TempDir Path directory) throws IOException {
        Path first = directory.resolve("first.java");
        Path second = directory.resolve("second.java");
        Files.writeString(first, "class First {}\n");
        Files.writeString(second, "class Second {}\n");
        OverlayCandidate firstCandidate = candidate("a/First.java", first, "same.Type");
        OverlayCandidate secondCandidate = candidate("b/Second.java", second, "same.Type");

        OverlayException exception = assertThrows(
                OverlayException.class,
                () -> SourceOverlayResolver.validateFqcnCandidates(List.of(firstCandidate, secondCandidate)));

        assertEquals(OverlayErrorCode.FQCN_COLLISION, exception.errorCode());
        assertEquals("b/Second.java", exception.logicalPath());
        assertEquals("same.Type", exception.fieldPath());
    }

    @Test
    @DisplayName("绝对路径和符号链接根外逃逸应失败")
    void symlinkEscapeFails(@TempDir Path directory) throws IOException {
        Path root = directory.resolve("root");
        Path outside = directory.resolve("outside.txt");
        Files.createDirectories(root);
        Files.writeString(outside, "outside");
        try {
            Files.createSymbolicLink(root.resolve("escape.txt"), outside);
        } catch (UnsupportedOperationException | IOException exception) {
            return;
        }

        OverlayException exception = assertThrows(
                OverlayException.class,
                () -> resolve(List.of(root(SourceLayer.SHARED, "shared", "shared:0", root))));

        assertEquals(OverlayErrorCode.PATH_ESCAPE, exception.errorCode(), "符号链接逃逸应被拒绝");
        assertEquals(SourceLayer.SHARED, exception.layer());
        assertEquals("shared:0", exception.rootIdentity());
    }

    @Test
    @DisplayName("资源策略应真正控制元数据候选")
    void resourcePoliciesAreExplicit(@TempDir Path directory) throws IOException {
        Path metadataShared = root(directory, "metadata-shared", "fabric.mod.json", "{\"id\":\"shared\"}");
        Path metadataTarget = root(directory, "metadata-target", "fabric.mod.json", "{\"id\":\"target\"}");
        List<SourceRoot> roots = List.of(
                root(SourceLayer.SHARED, "shared", "shared:1", metadataShared),
                root(SourceLayer.TARGET, "target", "target:metadata", metadataTarget));

        OverlayException exception = assertThrows(
                OverlayException.class,
                () -> resolve(roots, ResourceStrategy.ERROR_ON_METADATA_COLLISION));
        assertEquals(OverlayErrorCode.METADATA_COLLISION, exception.errorCode(), "元数据多候选应显式失败");
        assertEquals("fabric.mod.json", exception.logicalPath());

        OverlayManifest selected = resolve(roots, ResourceStrategy.SELECT_HIGHEST);
        assertEquals(SourceLayer.TARGET, selected.selected().get(0).layer(), "显式选择策略应选择最高层");
        assertEquals(1, selected.shadowed().size(), "显式选择策略应记录 shadowed");

        Path ordinaryShared = root(directory, "ordinary-shared", "data.txt", "shared");
        Path ordinaryTarget = root(directory, "ordinary-target", "data.txt", "target");
        OverlayManifest ordinary = resolve(List.of(
                root(SourceLayer.SHARED, "shared", "shared:2", ordinaryShared),
                root(SourceLayer.TARGET, "target", "target:data", ordinaryTarget)));
        assertEquals(SourceLayer.TARGET, ordinary.selected().get(0).layer(), "普通资源默认选择最高层");
    }

    @Test
    @DisplayName("不同根声明顺序应生成相同 manifest 字节和摘要")
    void manifestIsStableAndPortable(@TempDir Path directory) throws IOException {
        Path shared = root(directory, "stable-shared", "src/Foo.java", "class Foo {}\n");
        Path target = root(directory, "stable-target", "src/Bar.java", "class Bar {}\n");
        SourceRoot sharedRoot = root(SourceLayer.SHARED, "shared", "shared:0", shared);
        SourceRoot targetRoot = root(SourceLayer.TARGET, "target", "target:0", target);
        OverlayManifest first = resolve(List.of(sharedRoot, targetRoot));
        OverlayManifest second = resolve(List.of(targetRoot, sharedRoot));

        assertArrayEquals(OverlayManifestSerializer.canonicalBytes(first),
                OverlayManifestSerializer.canonicalBytes(second), "不同声明顺序应生成相同 manifest 字节");
        assertEquals(first.contentSha256(), second.contentSha256(), "相同输入应产生相同 manifest 摘要");
        assertFalse(first.contentSha256().contains(directory.toString()), "manifest 摘要不得包含机器路径");
        assertEquals(first.selected(), second.selected(), "manifest 选中项应稳定");
    }

    @Test
    @DisplayName("规范清单不含摘要或空 FQCN，落盘清单应含摘要并创建父目录")
    void manifestOutputKeepsCanonicalAndWrittenFieldsDistinct(@TempDir Path directory) throws IOException {
        Path shared = root(directory, "serializer-shared", "docs/readme.txt", "a");
        OverlayManifest manifest = resolve(List.of(root(SourceLayer.SHARED, "shared", "shared:0", shared)));
        String expected = "{\"layerOrder\":[\"target\",\"loader\",\"version-family\",\"shared\"],"
                + "\"loader\":\"fabric\",\"minecraftVersion\":\"1.21.1\",\"resolverVersion\":\"phase-3.2\","
                + "\"resourceStrategies\":{\"metadata\":\"ERROR_ON_METADATA_COLLISION\"},"
                + "\"selected\":[{\"fileType\":\"resource\",\"layer\":\"shared\",\"logicalPath\":\"docs/readme.txt\","
                + "\"rootIdentity\":\"shared:0\","
                + "\"sha256\":\"ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb\"}],"
                + "\"shadowed\":[],\"targetId\":\"fabric-1.21.1\",\"versionFamily\":\"1.21\"}";
        byte[] canonical = OverlayManifestSerializer.canonicalBytes(manifest);
        Path output = directory.resolve("nested/manifests/overlay.json");
        OverlayManifestSerializer.write(output, manifest);

        var json = new ObjectMapper();
        var written = (ObjectNode) json.readTree(Files.readAllBytes(output));
        assertEquals(manifest.contentSha256(), written.remove("contentSha256").textValue(), "落盘清单应附带摘要");
        assertEquals(json.readTree(canonical), written, "落盘清单除摘要外应与规范版本同构");
        assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), canonical, "规范清单须保持既有字节");
    }

    @Test
    @DisplayName("条目限额应同时计入源根、子目录和普通文件")
    void entryLimitCountsEveryItemIncludingRoot(@TempDir Path directory) throws IOException {
        Path path = root(directory, "entry-root", "docs/text.txt", "text");
        SourceRoot source = root(SourceLayer.SHARED, "shared", "shared:entries", path);

        assertLimitFailure(new SourceOverlayResolver.Limits(2, 4, 16, 32), "limits.entries", "docs/text.txt", source);
    }

    @Test
    @DisplayName("深度从源根的零层起算，超过一层的普通文件应被拒绝")
    void depthLimitRejectsNestedFile(@TempDir Path directory) throws IOException {
        Path path = root(directory, "depth-root", "docs/text.txt", "text");
        SourceRoot source = root(SourceLayer.SHARED, "shared", "shared:depth", path);

        assertLimitFailure(new SourceOverlayResolver.Limits(8, 1, 16, 32), "limits.depth", "docs/text.txt", source);
    }

    @Test
    @DisplayName("单文件限额应按字节而非字符计量")
    void fileByteLimitCountsUtf8Bytes(@TempDir Path directory) throws IOException {
        Path path = root(directory, "file-bytes-root", "text.txt", "春日");
        SourceRoot source = root(SourceLayer.SHARED, "shared", "shared:file-bytes", path);

        assertLimitFailure(new SourceOverlayResolver.Limits(8, 4, 5, 32), "limits.fileBytes", "text.txt", source);
    }

    @Test
    @DisplayName("已选和被覆盖的普通资源应共享跨根总字节额度")
    void totalByteLimitCountsShadowedCandidatesAcrossRoots(@TempDir Path directory) throws IOException {
        Path shared = root(directory, "bytes-shared", "text.txt", "base");
        Path target = root(directory, "bytes-target", "text.txt", "next");

        assertLimitFailure(
                new SourceOverlayResolver.Limits(8, 4, 8, 7),
                "limits.totalBytes",
                "text.txt",
                root(SourceLayer.TARGET, "fabric-1.21.1", "target:bytes", target),
                root(SourceLayer.SHARED, "shared", "shared:bytes", shared));
    }

    @Test
    @DisplayName("不同源根的空子目录也应共享条目额度")
    void entryLimitCountsEmptyDirectoriesAcrossRoots(@TempDir Path directory) throws IOException {
        Path shared = directory.resolve("empty-shared");
        Path target = directory.resolve("empty-target");
        Files.createDirectories(shared.resolve("empty"));
        Files.createDirectories(target.resolve("empty"));

        assertLimitFailure(
                new SourceOverlayResolver.Limits(3, 4, 16, 32),
                "limits.entries",
                "empty",
                root(SourceLayer.SHARED, "shared", "shared:empty", shared),
                root(SourceLayer.TARGET, "fabric-1.21.1", "target:empty", target));
    }

    @Test
    @DisplayName("四项限额恰好用满仍应成功，同一解析器的下一次解析应重置额度")
    void exactLimitsAllowRepeatedResolutions(@TempDir Path directory) throws IOException {
        Path firstPath = root(directory, "first-boundary-root", "docs/first.txt", "text");
        Path secondPath = root(directory, "second-boundary-root", "docs/second.txt", "more");
        OverlayRequest firstRequest = request(List.of(root(SourceLayer.SHARED, "shared", "shared:first", firstPath)));
        OverlayRequest secondRequest = request(List.of(root(SourceLayer.SHARED, "shared", "shared:second", secondPath)));
        SourceOverlayResolver resolver = new SourceOverlayResolver(new SourceOverlayResolver.Limits(3, 2, 4, 4));

        OverlayManifest first = assertDoesNotThrow(() -> resolver.resolve(firstRequest), "四项预算恰好用满时应成功");
        assertEquals(1, first.selected().size(), "首次解析应选中一个文件");
        assertEquals("docs/first.txt", first.selected().get(0).logicalPath(), "首次解析应返回第一份文件");
        OverlayManifest second = assertDoesNotThrow(() -> resolver.resolve(secondRequest), "下一次调用应分配完整额度");
        assertEquals(1, second.selected().size(), "再次解析应选中一个文件");
        assertEquals("docs/second.txt", second.selected().get(0).logicalPath(), "再次解析不应复用第一份结果");
    }

    @Test
    @DisplayName("引入限额后，普通资源的选中与被覆盖摘要及规范清单身份应保持不变")
    void limitsPreserveCandidateSha256AndManifestIdentity(@TempDir Path directory) throws IOException {
        Path shared = root(directory, "hash-shared", "docs/guide.txt", "默认说明\n");
        Path target = root(directory, "hash-target", "docs/guide.txt", "构建资源示例\n".repeat(4096) + "结束\n");
        OverlayRequest request = request(List.of(
                root(SourceLayer.SHARED, "shared", "shared:guide", shared),
                root(SourceLayer.TARGET, "fabric-1.21.1", "target:guide", target)));
        SourceOverlayResolver resolver = new SourceOverlayResolver(
                new SourceOverlayResolver.Limits(8, 4, 96 * 1024L, 128 * 1024L));

        OverlayManifest standard = new SourceOverlayResolver().resolve(request);
        OverlayManifest limited = assertDoesNotThrow(() -> resolver.resolve(request), "限额内的普通资源应成功解析");

        assertEquals(1, limited.selected().size(), "应记录一项选中资源");
        assertEquals(1, limited.shadowed().size(), "应记录一项被覆盖资源");
        assertEquals("2dddfaef36145d00bfa4be32a1c19bd9941e87f44746e603a3d86a7ea4d92401",
                limited.selected().get(0).sha256(), "选中资源摘要应覆盖全部字节，包括结尾");
        assertEquals("2c1f7297f145f11268b7e648d55bd89bb582db76b5e4071f9744767bbff57a97",
                limited.shadowed().get(0).sha256(), "被覆盖资源也应有自己的内容摘要");
        byte[] canonical = OverlayManifestSerializer.canonicalBytes(limited);
        assertArrayEquals(OverlayManifestSerializer.canonicalBytes(standard), canonical, "限额不应改变规范清单字节");
        String expectedSha256 = "28f74adb31e8283ccca46b153f23cbabe31ab0683504e90fff9bc9a1e06e8b8c";
        assertEquals(expectedSha256, ChecksumVerifier.sha256(canonical), "规范清单字节应保持既有摘要");
        assertEquals(expectedSha256, limited.contentSha256(), "清单内容身份应保持既有摘要");
    }

    private static void assertLimitFailure(
            SourceOverlayResolver.Limits limits, String fieldPath, String logicalPath, SourceRoot... roots) {
        List<SourceRoot> sources = List.of(roots);
        OverlayException exception = assertThrows(
                OverlayException.class,
                () -> new SourceOverlayResolver(limits).resolve(request(sources)),
                "超出指定限额时应拒绝解析：" + fieldPath);
        assertEquals(OverlayErrorCode.READ_FAILURE, exception.errorCode(), "超限应返回读取失败错误码");
        assertEquals(fieldPath, exception.fieldPath(), "诊断应标明超限项");
        assertEquals(logicalPath, exception.logicalPath(), "诊断应保留触发超限的逻辑路径");
        assertTrue(sources.stream().anyMatch(source -> source.layer() == exception.layer()
                        && source.identity().equals(exception.rootIdentity())),
                "诊断应保留触发超限的层和对应的根身份");
    }

    private static OverlayManifest resolve(List<SourceRoot> roots) {
        return new SourceOverlayResolver().resolve(request(roots));
    }

    private static OverlayManifest resolve(List<SourceRoot> roots, ResourceStrategy metadataStrategy) {
        return new SourceOverlayResolver().resolve(request(roots, metadataStrategy));
    }

    private static OverlayRequest request(List<SourceRoot> roots) {
        return request(roots, ResourceStrategy.ERROR_ON_METADATA_COLLISION);
    }

    private static OverlayRequest request(List<SourceRoot> roots, ResourceStrategy metadataStrategy) {
        return new OverlayRequest(
                "fabric-1.21.1",
                "1.21.1",
                "1.21",
                LoaderId.FABRIC,
                roots,
                Map.of("metadata", metadataStrategy));
    }

    private static OverlayCandidate candidate(String logicalPath, Path file, String fqcn) {
        return new OverlayCandidate(logicalPath, SourceLayer.SHARED, "shared:test", file, "sha", "java", fqcn);
    }

    private static SourceRoot root(SourceLayer layer, String key, String identity, Path path) {
        return new SourceRoot(layer, key, identity, path.toString(), path);
    }

    private static Path root(Path directory, String name, String relative, String content) throws IOException {
        Path root = directory.resolve(name);
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return root;
    }
}
