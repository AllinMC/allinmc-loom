package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StructuredPathCompatibilityTest {
    @Test
    @DisplayName("制品路径保留相对盘符、空格和非 ASCII，并按既有顺序报错")
    void artifactPathsPreserveLiteralNamesAndFirstError() {
        String name = "C:relative/资料 空格.jar";
        assertEquals(name, ArtifactPathRules.relativePath(name, "test.path"), "相对逻辑路径不得改写");
        assertEquals("._a-", ArtifactPathRules.token("._a-", "test.token"), "制品标识首位允许点");
        assertManifestPathError("A:/folder.jar", "必须是安全的规范相对路径");
        assertManifestPathError("a/../file", "不得包含空段、. 或 ..");
        assertManifestPathError("a\t/../file", "不得包含控制字符");
        assertManifestPathError("a/b/", "不得包含空段、. 或 ..");
        assertEquals("C:/资料\u2028.txt", ArtifactPathRules.relativePath("C:/资料\u2028.txt", "test.path"),
                "旧规则未将含 Unicode 行分隔符的该相对文本判为盘符绝对路径");
    }

    @Test
    @DisplayName("输入键保留非 ASCII 和相对盘符原字节，拒绝空段和绝对盘符")
    void inputKeyPreservesOriginalLogicalBytes() {
        String name = "C:relative/资料 空格.jar";
        String json = new String(InputKeyCodec.encode(1, overlay(name)).canonicalBytes(), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"logicalPath\":\"" + name + "\""), "规范字节保留原始路径");
        for (String invalid : List.of("C:/file", "a//b", "a/./b", "a/b/")) {
            var exception = assertThrows(InputKeyException.class, () -> InputKeyCodec.encode(1, overlay(invalid)),
                    "输入键必须拒绝此绝对路径或非法路径段");
            assertEquals("logicalPath", exception.fieldPath(), "诊断必须定位逻辑路径");
        }
    }

    @Test
    @DisplayName("打包条目保留相对盘符和原有换行行为，只归一反斜杠")
    void packageEntriesPreserveLiteralNames() {
        assertEquals("C:relative/资料 空格.txt", FabricPackageEntry.normalizeName("C:relative\\资料 空格.txt"),
                "反斜杠归一为斜杠，不改变其他字面值");
        assertEquals("C:/x\n.txt", FabricPackageEntry.normalizeName("C:/x\n.txt"), "保留旧规则对换行的边界");
        for (String invalid : List.of("C:\\file", "a//b", "a/../b", "a/b/")) {
            var exception = assertThrows(FabricPackageException.class, () -> FabricPackageEntry.normalizeName(invalid),
                    "打包必须拒绝绝对路径或非法路径段");
            assertEquals(FabricPackageException.PATH_CODE, exception.code(), "诊断码不得变化");
        }
    }

    @Test
    @DisplayName("计划标识首位只允许 ASCII 字母数字，最长为 128 字符")
    void planIdsKeepFirstCharacterAndLengthRules() {
        assertTrue(BuildPlanBuilder.isPlanId("a" + "_".repeat(127)), "最长合法标识必须通过");
        for (String id : List.of(".a", "_a", "é1", "９a", "a\n", "a".repeat(129))) {
            assertFalse(BuildPlanBuilder.isPlanId(id), "必须拒绝非法首位、字符或长度");
        }
    }

    @Test
    @DisplayName("源码事实只允许三个 ASCII 数字及小写 jar 后缀")
    void classpathFileNamesRequireExactlyThreeAsciiDigits() {
        assertEquals("007.jar", classpath("007.jar").fileName(), "文件名保留前导零");
        for (String name : List.of("07.jar", "0007.jar", "００７.jar", "007.JAR", "007.jar\n")) {
            var exception = assertThrows(FabricExecutionException.class, () -> classpath(name),
                    "非规范文件名必须拒绝");
            assertEquals("artifacts", exception.fieldPath(), "诊断必须定位构件列表");
        }
    }

    private static void assertManifestPathError(String value, String message) {
        var exception = assertThrows(ArtifactManifestException.class,
                () -> ArtifactPathRules.relativePath(value, "test.path"), "制品路径必须拒绝此输入");
        assertEquals(ArtifactManifestException.PATH_CODE, exception.code(), "诊断码不得变化");
        assertEquals("test.path", exception.fieldPath(), "诊断字段不得变化");
        assertEquals(message, exception.getMessage(), "保留原有失败类别及优先级");
    }

    private static InputKeyInputs.Overlay overlay(String name) {
        return new InputKeyInputs.Overlay(Set.of(new InputKeyInputs.OverlayEntry(name, "resource", "a".repeat(64), "replace")),
                List.of("shared"), "last-wins", java.util.Map.of());
    }

    private static FabricSourceFacts.ClasspathArtifact classpath(String fileName) {
        return new FabricSourceFacts.ClasspathArtifact(fileName, "g:a:1.2+build",
                "https://maven.fabricmc.net/g/a/1.2+build/a-1.2+build.jar", "a".repeat(64), 1);
    }
}
