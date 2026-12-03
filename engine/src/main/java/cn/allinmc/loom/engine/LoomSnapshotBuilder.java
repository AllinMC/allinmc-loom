package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.CacheModel;
import cn.allinmc.loom.model.ExecutionModel;
import cn.allinmc.loom.model.LoaderId;
import cn.allinmc.loom.model.LoomErrorCode;
import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomTarget;
import cn.allinmc.loom.model.LoomValidationException;
import cn.allinmc.loom.model.MappingModel;
import cn.allinmc.loom.model.SourceModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 将 Gradle 无关的标量输入校验并转换为不可变快照。 */
public final class LoomSnapshotBuilder {
    private LoomSnapshotBuilder() {
        // 仅提供无状态的快照构建方法。
    }

    public static LoomSnapshot build(
            String minecraftVersion,
            List<String> loaderIds,
            boolean parallel,
            int maxWorkers,
            int maxProcesses,
            int maxLegacyProcesses,
            boolean failFast,
            String mappingPolicy,
            Map<String, String> mappingOptions,
            List<String> sourceRoots,
            boolean cacheEnabled) {
        validateMinecraftVersion(minecraftVersion);
        List<LoaderId> loaders = parseLoaders(loaderIds);
        validateConcurrency(maxWorkers, "loom.execution.maxWorkers");
        validateConcurrency(maxProcesses, "loom.execution.maxProcesses");
        validateConcurrency(maxLegacyProcesses, "loom.execution.maxLegacyProcesses");

        List<LoomTarget> targets = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (int index = 0; index < loaders.size(); index++) {
            LoaderId loader = loaders.get(index);
            String identity = minecraftVersion + ":" + loader.value();
            if (!identities.add(identity)) {
                throw new LoomValidationException(
                        LoomErrorCode.TARGET_DUPLICATE,
                        "loom.loaders[" + index + "]",
                        "Minecraft 版本与 Loader 目标重复");
            }
            targets.add(new LoomTarget(minecraftVersion, loader));
        }

        return new LoomSnapshot(
                minecraftVersion,
                loaders,
                targets,
                new ExecutionModel(parallel, maxWorkers, maxProcesses, maxLegacyProcesses, failFast),
                new MappingModel(mappingPolicy, mappingOptions),
                new SourceModel(sourceRoots),
                new CacheModel(cacheEnabled));
    }

    private static void validateMinecraftVersion(String minecraftVersion) {
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            throw new LoomValidationException(
                    LoomErrorCode.MINECRAFT_VERSION_MISSING,
                    "loom.minecraft.version",
                    "Minecraft 版本不能为空");
        }
    }

    private static List<LoaderId> parseLoaders(List<String> loaderIds) {
        List<LoaderId> loaders = new ArrayList<>();
        for (int index = 0; index < loaderIds.size(); index++) {
            String value = loaderIds.get(index);
            LoaderId loader = LoaderId.tryParse(value).orElse(null);
            if (loader == null) {
                throw new LoomValidationException(
                        LoomErrorCode.LOADER_ID_INVALID,
                        "loom.loaders[" + index + "]",
                        "Loader 必须是 fabric、forge 或 neoforge");
            }
            loaders.add(loader);
        }
        return List.copyOf(loaders);
    }

    private static void validateConcurrency(int value, String fieldPath) {
        if (value < 1) {
            throw new LoomValidationException(
                    LoomErrorCode.EXECUTION_CONCURRENCY_INVALID,
                    fieldPath,
                    "并发值必须是正整数");
        }
    }
}
