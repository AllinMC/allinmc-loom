package cn.allinmc.loom.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Collectors;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("FR-06C 映射锁任务")
class LockTaskTest {
    private static final String CATALOG_RESOURCE = "/fixtures/mapping-catalog.json";
    private static final String DATABASE_RESOURCE = "/fixtures/version-database.json";
    private static final String TWO_TARGET_DATABASE_RESOURCE = "/fixtures/version-database-two-targets.json";
    private static final String TWO_TARGET_DIGEST_RESOURCE = "/fixtures/version-database-two-targets.json.sha256";
    private static final String SCHEMA_RESOURCE = "/fixtures/target.schema.json";

    @Test
    @DisplayName("旧 DSL 未声明目录表时仍应保持原有校验兼容")
    void legacyDslWithoutFixtureCatalogRemainsCompatible(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "legacy-lock-fixture");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom { minecraft { version = 'test-minecraft' }; loaders { fabric() } }\n");

        BuildResult result = run(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("DSL 校验通过：1 个目标"), "未启用锁流程时应保持旧 DSL 校验行为");
        assertFalse(Files.exists(lockPath(projectDir)), "旧 DSL 校验不应创建锁文件");
    }

    @Test
    @DisplayName("声明目录表但缺少锁时只读校验应返回锁缺失错误")
    void validateDeclaredFixtureRequiresLock(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);

        BuildResult result = runAndFail(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("AICL-LOCK-MISSING"), "缺少锁时应要求显式运行 loomUpdateLock");
        assertFalse(Files.exists(lockPath(projectDir)), "只读校验失败不应留下锁文件");
    }

    @Test
    @DisplayName("同一调用同时请求更新和校验时应先更新再验证")
    void updatePrecedesValidateInSameInvocation(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);

        BuildResult result = run(projectDir, "loomValidate", "loomUpdateLock");
        List<String> taskPaths = result.getTasks().stream().map(task -> task.getPath()).collect(Collectors.toList());

        assertTrue(
                taskPaths.indexOf(":loomUpdateLock") >= 0,
                "同调用应执行显式锁更新任务");
        assertTrue(
                taskPaths.indexOf(":loomValidate") >= 0,
                "同调用应执行只读锁校验任务");
        assertTrue(
                taskPaths.indexOf(":loomUpdateLock") < taskPaths.indexOf(":loomValidate"),
                "同调用必须先更新锁再验证锁");
    }

    @Test
    @DisplayName("首次更新应写锁且同字节重复更新保持内容和修改时间")
    void updateWritesLockAndPreservesBytesAndModificationTime(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);

        BuildResult first = run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] firstBytes = Files.readAllBytes(lock);
        FileTime firstTime = Files.getLastModifiedTime(lock);
        BuildResult second = run(projectDir, "loomUpdateLock");

        assertTaskSuccess(first, "loomUpdateLock");
        assertTaskSuccess(second, "loomUpdateLock");
        assertTrue(firstBytes.length > 0, "首次更新应写入非空锁文件");
        assertEquals(firstBytes.length, Files.size(lock), "重复更新应保持锁文件长度");
        assertTrue(java.util.Arrays.equals(firstBytes, Files.readAllBytes(lock)), "重复更新应保持锁文件字节");
        assertEquals(firstTime, Files.getLastModifiedTime(lock), "重复更新不应替换同字节锁文件");
        assertNotCached(second, "显式更新任务不能被 up-to-date 或 build cache 跳过");
    }

    @Test
    @DisplayName("锁定只读校验第二次执行应复用配置缓存")
    void validateReusesConfigurationCacheOffline(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");

        run(projectDir, "loomValidate");
        BuildResult second = run(projectDir, "loomValidate");

        assertTrue(second.getOutput().contains("Reusing configuration cache.")
                        || second.getOutput().contains("Configuration cache entry reused."),
                "锁校验第二次执行应复用配置缓存");
    }

    @Test
    @DisplayName("启用构建缓存连续执行显式更新时两次任务都应成功执行")
    void updateWithBuildCacheRemainsSuccessful(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);

        BuildResult first = run(projectDir, "loomUpdateLock", "--build-cache");
        BuildResult second = run(projectDir, "loomUpdateLock", "--build-cache");

        assertTaskSuccess(first, "loomUpdateLock");
        assertTaskSuccess(second, "loomUpdateLock");
        assertNotCached(first, "首次显式更新不应来自缓存");
        assertNotCached(second, "二次显式更新不应来自缓存");
    }

    @Test
    @DisplayName("Kotlin DSL 新增高优先级候选时普通校验仍钉住旧锁，显式更新后才改选")
    void kotlinDslKeepsLockedSelectionUntilExplicitUpdate(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeKotlinBuild(projectDir);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] oldBytes = Files.readAllBytes(lock);
        FileTime oldTime = Files.getLastModifiedTime(lock);
        assertTrue(new String(oldBytes, StandardCharsets.UTF_8).contains("\"mappingVersion\":\"1.0\""),
                "初始锁应记录旧映射版本");

        copyResource("/fixtures/mapping-catalog-upgrade.json", projectDir.resolve("fixtures/mapping-catalog.json"));
        BuildResult validate = run(projectDir, "loomValidate");
        assertTaskSuccess(validate, "loomValidate");
        assertLockUnchanged(lock, oldBytes, oldTime, "新增高优先级候选不应使普通校验改写旧锁");

        BuildResult update = run(projectDir, "loomUpdateLock");
        assertTaskSuccess(update, "loomUpdateLock");
        String updatedLock = Files.readString(lock);
        assertTrue(updatedLock.contains("\"mappingVersion\":\"2.0\""), "显式更新应改选高优先级映射");
        assertFalse(java.util.Arrays.equals(oldBytes, Files.readAllBytes(lock)), "显式更新改选后锁字节应变化");
        assertTaskSuccess(run(projectDir, "loomValidate"), "loomValidate");
    }

    @Test
    @DisplayName("实际映射内容漂移时校验应失败且保持旧锁字节")
    void contentDriftFailsWithoutChangingLock(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] oldBytes = Files.readAllBytes(lock);
        FileTime oldTime = Files.getLastModifiedTime(lock);
        changeCatalog(projectDir, "\"contentBase64\": \"bWFwcGluZy1h\"", "\"contentBase64\": \"bWFwcGluZy1i\"");

        BuildResult result = runAndFail(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("AICL-MAPPING-CHECKSUM-MISMATCH"), "内容漂移应保留映射摘要错误");
        assertLockUnchanged(lock, oldBytes, oldTime, "内容漂移失败不应修改旧锁");
    }

    @Test
    @DisplayName("目标命名空间漂移时校验应失败且保持旧锁字节")
    void targetDriftFailsWithoutChangingLock(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] oldBytes = Files.readAllBytes(lock);
        FileTime oldTime = Files.getLastModifiedTime(lock);
        changeCatalog(projectDir, "\"targetNamespace\": \"named\"", "\"targetNamespace\": \"intermediary\"");

        BuildResult result = runAndFail(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("AICL-MAPPING-LOCK-MISMATCH"), "目标漂移应保留映射锁定错误");
        assertLockUnchanged(lock, oldBytes, oldTime, "目标漂移失败不应修改旧锁");
    }

    @Test
    @DisplayName("来源证明漂移时校验应失败且保持旧锁字节")
    void provenanceDriftFailsWithoutChangingLock(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] oldBytes = Files.readAllBytes(lock);
        FileTime oldTime = Files.getLastModifiedTime(lock);
        changeCatalog(projectDir, "fixture-revision-a", "fixture-revision-changed");

        BuildResult result = runAndFail(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("AICL-LOCK-"), "来源漂移应返回锁流程错误");
        assertLockUnchanged(lock, oldBytes, oldTime, "来源漂移失败不应修改旧锁");
    }

    @Test
    @DisplayName("损坏旧锁和第二目标失败时都不得覆盖旧锁字节")
    void corruptLockAndSecondTargetFailurePreserveOldBytes(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, true);
        writeBuild(projectDir, "fabric(); forge()", true);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        byte[] validBytes = Files.readAllBytes(lock);
        Files.writeString(lock, "{}\n", StandardCharsets.UTF_8);
        byte[] corruptBytes = Files.readAllBytes(lock);
        BuildResult corruptUpdate = runAndFail(projectDir, "loomUpdateLock");
        assertTrue(corruptUpdate.getOutput().contains("AICL-LOCK-"), "损坏旧锁更新应失败");
        assertTrue(java.util.Arrays.equals(corruptBytes, Files.readAllBytes(lock)), "损坏旧锁失败后不得覆盖原始字节");

        Files.write(lock, validBytes);
        run(projectDir, "loomUpdateLock");
        byte[] oldBytes = Files.readAllBytes(lock);
        changeCatalog(projectDir, "\"contentBase64\": \"bWFwcGluZy1i\"", "\"contentBase64\": \"bWFwcGluZy1h\"");
        BuildResult secondTargetFailure = runAndFail(projectDir, "loomUpdateLock");

        assertTrue(secondTargetFailure.getOutput().contains("AICL-"), "第二目标失败应报告结构化错误");
        assertTrue(java.util.Arrays.equals(oldBytes, Files.readAllBytes(lock)), "第二目标失败不得发布部分新锁");
    }

    @Test
    @DisplayName("已有锁但移除 fixture 声明时只读校验应报告输入错误")
    void existingLockWithoutFixtureDeclarationFailsAsInput(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");
        writeBuild(projectDir, "fabric()", false);

        BuildResult result = runAndFail(projectDir, "loomValidate");

        assertTrue(result.getOutput().contains("AICL-LOCK-INPUT"), "已有锁但缺少 fixture 声明应报告输入错误");
    }

    @Test
    @DisplayName("未知锁 Schema 更新失败时应保持原始锁字节")
    void unknownLockSchemaFailsWithoutChangingBytes(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        run(projectDir, "loomUpdateLock");
        Path lock = lockPath(projectDir);
        String original = Files.readString(lock);
        assertTrue(original.contains("\"schemaVersion\":1"), "测试锁应包含 v1 Schema 字段");
        Files.writeString(lock, original.replace("\"schemaVersion\":1", "\"schemaVersion\":99"), StandardCharsets.UTF_8);
        byte[] oldBytes = Files.readAllBytes(lock);
        FileTime oldTime = Files.getLastModifiedTime(lock);

        BuildResult result = runAndFail(projectDir, "loomUpdateLock");

        assertTrue(result.getOutput().contains("AICL-LOCK-VERSION"), "未知锁 Schema 应报告版本错误");
        assertLockUnchanged(lock, oldBytes, oldTime, "未知锁 Schema 失败不应改写旧锁");
    }

    @Test
    @DisplayName("help 和 clean 阶段不应读取或写入映射锁")
    void helpAndCleanProtectLockFile(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, false);
        writeBuild(projectDir, "fabric()", true);
        Files.writeString(projectDir.resolve("build.gradle"), "apply plugin: 'base'\n", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);

        run(projectDir, "help");
        run(projectDir, "clean");

        Path lock = lockPath(projectDir);
        assertFalse(Files.exists(lock), "无锁时 help 和 clean 不应创建映射锁");

        run(projectDir, "loomUpdateLock");
        byte[] validBytes = Files.readAllBytes(lock);
        FileTime validTime = Files.getLastModifiedTime(lock);
        run(projectDir, "clean");
        assertLockUnchanged(lock, validBytes, validTime, "clean 不应删除或修改真实锁");

        Files.writeString(lock, "{损坏的锁\n", StandardCharsets.UTF_8);
        byte[] corruptBytes = Files.readAllBytes(lock);
        FileTime corruptTime = Files.getLastModifiedTime(lock);
        run(projectDir, "help");
        run(projectDir, "clean");
        assertLockUnchanged(lock, corruptBytes, corruptTime, "help 和 clean 不应解析或修改损坏旧锁");
    }

    @Test
    @DisplayName("双 Loader 更新应将两个目标都写入同一份锁")
    void twoLoadersPersistBothTargets(@TempDir Path projectDir) throws IOException {
        prepareFixture(projectDir, true);
        writeBuild(projectDir, "fabric(); forge()", true);

        BuildResult result = run(projectDir, "loomUpdateLock");
        String lock = Files.readString(lockPath(projectDir));

        assertTaskSuccess(result, "loomUpdateLock");
        assertEquals(2, count(lock, "\"recordId\""), "双 Loader 锁应包含两个目标记录");
        assertTrue(lock.contains("test-unverified-fabric"), "锁应保留 fabric 目标");
        assertTrue(lock.contains("test-unverified-forge"), "锁应保留 forge 目标");
    }

    @Test
    @DisplayName("isolated-projects 下子项目只应写入各自的锁")
    void isolatedProjectsWriteOwnLocks(@TempDir Path projectDir) throws IOException {
        writeSettings(projectDir, "isolated-lock-fixture", "include ':one', ':two'");
        Files.writeString(projectDir.resolve("build.gradle"), "");
        for (String name : List.of("one", "two")) {
            Path child = projectDir.resolve(name);
            prepareFixture(child, false);
            writeBuild(child, "fabric()", true);
        }

        BuildResult result = run(projectDir, ":one:loomUpdateLock", ":two:loomUpdateLock", "--isolated-projects");

        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"), "隔离项目下两个子项目都应成功更新");
        assertTrue(Files.exists(projectDir.resolve("one/gradle/allinmc-loom.lock")), "one 只能写自己的锁");
        assertTrue(Files.exists(projectDir.resolve("two/gradle/allinmc-loom.lock")), "two 只能写自己的锁");
        assertFalse(Files.exists(lockPath(projectDir)), "根项目不应代写子项目锁");
    }

    private static void prepareFixture(Path projectDir, boolean twoTargets) throws IOException {
        Files.createDirectories(projectDir);
        copyResource(twoTargets ? TWO_TARGET_DATABASE_RESOURCE : DATABASE_RESOURCE,
                projectDir.resolve("gradle/allinmc-loom.database.json"));
        if (twoTargets) {
            copyResource(TWO_TARGET_DIGEST_RESOURCE,
                    projectDir.resolve("gradle/allinmc-loom.database.json.sha256"));
        } else {
            copyResource("/fixtures/version-database.json.sha256",
                    projectDir.resolve("gradle/allinmc-loom.database.json.sha256"));
        }
        copyResource(SCHEMA_RESOURCE, projectDir.resolve("schemas/target.schema.json"));
        copyResource(CATALOG_RESOURCE, projectDir.resolve("fixtures/mapping-catalog.json"));
    }

    private static void writeKotlinBuild(Path projectDir) throws IOException {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = \"kotlin-lock-fixture\"\n");
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                "plugins { id(\"cn.allinmc.loom\") }\n"
                        + "loom {\n"
                        + "    minecraft { version = \"test-minecraft\" }\n"
                        + "    loaders { fabric() }\n"
                        + "    mappings {\n"
                        + "        fixtureCatalog.set(layout.projectDirectory.file(\"fixtures/mapping-catalog.json\"))\n"
                        + "    }\n"
                        + "}\n");
    }

    private static void writeBuild(Path projectDir, String loaders, boolean withCatalog) throws IOException {

        String catalog = withCatalog
                ? "\n        fixtureCatalog.set(layout.projectDirectory.file('fixtures/mapping-catalog.json'))"
                : "";
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "plugins { id 'cn.allinmc.loom' }\n"
                        + "loom {\n"
                        + "    minecraft { version = 'test-minecraft' }\n"
                        + "    loaders { " + loaders + " }\n"
                        + "    mappings {" + catalog + "\n    }\n"
                        + "}\n");
    }

    private static void writeSettings(Path projectDir, String name, String... extraLines) throws IOException {
        String suffix = extraLines.length == 0 ? "" : String.join("\n", extraLines) + "\n";
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                "pluginManagement { repositories { gradlePluginPortal() } }\n"
                        + "rootProject.name = '" + name + "'\n"
                        + suffix);
    }

    private static BuildResult run(Path projectDir, String... arguments) {
        return runner(projectDir, arguments).build();
    }

    private static BuildResult runAndFail(Path projectDir, String... arguments) {
        return runner(projectDir, arguments).buildAndFail();
    }

    private static GradleRunner runner(Path projectDir, String... arguments) {
        java.util.ArrayList<String> fullArguments = new java.util.ArrayList<>(List.of(arguments));
        fullArguments.add("--offline");
        fullArguments.add("--configuration-cache");
        fullArguments.add("--stacktrace");
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(fullArguments)
                .withPluginClasspath();
    }

    private static void assertTaskSuccess(BuildResult result, String taskName) {
        TaskOutcome outcome = result.getTasks().stream()
                .filter(task -> task.getPath().equals(":" + taskName))
                .map(task -> task.getOutcome())
                .findFirst()
                .orElse(null);
        assertEquals(TaskOutcome.SUCCESS, outcome, taskName + " 应实际执行并成功");
    }

    private static void assertNotCached(BuildResult result, String message) {
        TaskOutcome outcome = result.getTasks().stream()
                .filter(task -> task.getPath().endsWith("loomUpdateLock"))
                .map(task -> task.getOutcome())
                .findFirst()
                .orElse(null);
        assertNotNull(outcome, message + "：未找到任务结果");
        assertTrue(outcome != TaskOutcome.UP_TO_DATE && outcome != TaskOutcome.FROM_CACHE, message);
    }

    private static void assertLockUnchanged(Path lock, byte[] oldBytes, FileTime oldTime, String message)
            throws IOException {
        assertTrue(java.util.Arrays.equals(oldBytes, Files.readAllBytes(lock)), message + "：字节变化");
        assertEquals(oldTime, Files.getLastModifiedTime(lock), message + "：修改时间变化");
    }

    private static void changeCatalog(Path projectDir, String oldValue, String newValue) throws IOException {
        Path catalog = projectDir.resolve("fixtures/mapping-catalog.json");
        String content = Files.readString(catalog);
        assertTrue(content.contains(oldValue), "测试目录表应包含待变更字段");
        Files.writeString(catalog, content.replace(oldValue, newValue), StandardCharsets.UTF_8);
    }

    private static Path lockPath(Path projectDir) {
        return projectDir.resolve("gradle/allinmc-loom.lock");
    }

    private static int count(String value, String needle) {
        int count = 0;
        int start = 0;
        while ((start = value.indexOf(needle, start)) >= 0) {
            count++;
            start += needle.length();
        }
        return count;
    }

    private static void copyResource(String resource, Path target) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        try (InputStream input = LockTaskTest.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("找不到测试资源：" + resource);
            }
            Files.copy(input, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
