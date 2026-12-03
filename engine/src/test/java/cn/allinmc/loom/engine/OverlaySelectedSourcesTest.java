package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.OverlayRequest;
import cn.allinmc.loom.model.ResourceStrategy;
import cn.allinmc.loom.model.SourceLayer;
import cn.allinmc.loom.model.SourceRoot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OverlaySelectedSourcesTest {
    @Test
    @DisplayName("物化同次选择并复核 Java、资源和规范摘要")
    void materializesAndVerifies(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("source"));
        Files.writeString(root.resolve("Example.java"), "class Example {}\n");
        Files.writeString(root.resolve("fabric.mod.json"), "{}\n");
        var selection = selection(root);
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        OverlaySelectedSources.materialize(selection, output, manifest);
        var verified = OverlaySelectedSources.verify(output, manifest);
        assertEquals(selection.manifest().contentSha256(), verified.contentSha256());
        assertEquals(verified.contentSha256(), OverlaySelectedSources.manifestDigest(manifest));
        assertEquals(List.of(output.resolve("Example.java")), verified.javaFiles());
        assertEquals("fabric.mod.json", verified.resources().get(0).logicalPath());
        Files.writeString(output.resolve("fabric.mod.json"), "modified");
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest));
    }

    @Test
    @DisplayName("仅允许清理 Gradle 预创建的空目录，不删除无清单的既有文件")
    void clearsOnlyEmptyUnclaimedDirectory(@TempDir Path dir) throws IOException {
        Path selected = Files.createDirectory(dir.resolve("selected"));
        Path manifest = dir.resolve("manifest.json");
        OverlaySelectedSources.clear(selected, manifest);
        assertFalse(Files.exists(selected));

        Files.createDirectory(selected);
        Path existing = Files.writeString(selected.resolve("existing.txt"), "keep");
        assertThrows(IOException.class, () -> OverlaySelectedSources.clear(selected, manifest));
        assertEquals("keep", Files.readString(existing));
    }

    @Test
    @DisplayName("拒绝清单重复字段和目录额外项目")
    void rejectsDuplicateJsonAndExtraFile(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("source"));
        Files.writeString(root.resolve("data.txt"), "data");
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        OverlaySelectedSources.materialize(selection(root), output, manifest);
        Files.writeString(output.resolve("extra.txt"), "extra");
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest));
        Files.delete(output.resolve("extra.txt"));
        String content = Files.readString(manifest);
        Files.writeString(manifest, content.replaceFirst("\\{", "{\"targetId\":\"duplicate\","));
        assertThrows(IOException.class, () -> OverlaySelectedSources.manifestDigest(manifest));
    }

    @Test
    @DisplayName("源文件解析后变化或包含保留资源时不留下有效输出")
    void rejectsChangedAndReservedSources(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("source"));
        Path file = root.resolve("data.txt");
        Files.writeString(file, "before");
        var selection = selection(root);
        Files.writeString(file, "after");
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        assertThrows(IOException.class, () -> OverlaySelectedSources.materialize(selection, output, manifest));
        assertFalse(Files.exists(output));
        assertFalse(Files.exists(manifest));
        Files.writeString(root.resolve("Fake.class"), "not a class");
        assertThrows(IOException.class, () -> OverlaySelectedSources.materialize(selection(root), output, manifest));
        assertFalse(Files.exists(output));
        assertFalse(Files.exists(manifest));
    }

    @Test
    @DisplayName("根内符号链接可物化，选中视图中的符号链接被拒绝")
    void allowsInRootLinksButRejectsLinksInOutput(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("source"));
        Files.writeString(root.resolve("data.txt"), "data");
        Files.createSymbolicLink(root.resolve("alias.txt"), Path.of("data.txt"));
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        OverlaySelectedSources.materialize(selection(root), output, manifest);
        assertEquals("data", Files.readString(output.resolve("alias.txt")));
        Files.delete(output.resolve("alias.txt"));
        Files.createSymbolicLink(output.resolve("alias.txt"), Path.of("data.txt"));
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest));
    }

    @Test
    @DisplayName("选中清单保留非 ASCII 多级资源路径并拒绝原位替换成悬挂链接")
    void verifiesNestedLiteralResourceAndRejectsDanglingLink(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectory(dir.resolve("source"));
        String logical = "资源 目录/内层/资料.txt";
        Path input = root.resolve(logical);
        Files.createDirectories(input.getParent());
        Files.writeString(input, "data");
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        var selection = selection(root);
        OverlaySelectedSources.materialize(selection, output, manifest);
        var verified = OverlaySelectedSources.verify(output, manifest);
        assertEquals(selection.manifest().contentSha256(), verified.contentSha256(), "保持清单原有规范摘要");
        assertEquals(logical, verified.resources().get(0).logicalPath(), "父目录与名称均保留原字面值");
        Path selected = output.resolve(logical);
        Files.delete(selected);
        Files.createSymbolicLink(selected, Path.of("不存在.txt"));
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest), "不得接受悬挂链接");
    }

    @Test
    @DisplayName("目录缺少文件或包含多余空目录时拒绝验证")
    void rejectsMissingFilesAndExtraDirectories(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("source"));
        Files.writeString(root.resolve("data.txt"), "data");
        Path output = dir.resolve("selected");
        Path manifest = dir.resolve("manifest.json");
        OverlaySelectedSources.materialize(selection(root), output, manifest);
        Files.createDirectory(output.resolve("extra"));
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest));
        Files.delete(output.resolve("extra"));
        Files.delete(output.resolve("data.txt"));
        assertThrows(IOException.class, () -> OverlaySelectedSources.verify(output, manifest));
    }

    private static SourceOverlayResolver.Selection selection(Path root) {
        SourceRoot source = new SourceRoot(SourceLayer.SHARED, "shared", "shared:0", root.toString(), root);
        return new SourceOverlayResolver().resolveSelection(new OverlayRequest(
                "target", "1.21.1", "1.21", LoaderId.FABRIC, List.of(source),
                Map.of("metadata", ResourceStrategy.ERROR_ON_METADATA_COLLISION)));
    }
}
