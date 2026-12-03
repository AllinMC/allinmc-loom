package cn.allinmc.loom.engine;

import cn.allinmc.loom.model.BackendException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 显式提供的、按后端 ID 稳定排序的 fixture 注册表。 */
public final class FixtureBackendRegistry {
    private final List<FixtureBackend> backends;

    public FixtureBackendRegistry(List<FixtureBackend> backends) {
        if (backends == null || backends.isEmpty()) {
            throw inputInvalid("/backends", "后端列表不能为空");
        }
        Set<String> ids = new HashSet<>();
        List<FixtureBackend> copy = new ArrayList<>();
        for (int index = 0; index < backends.size(); index++) {
            FixtureBackend backend = backends.get(index);
            if (backend == null) {
                throw inputInvalid("/backends/" + index, "后端条目不能为空");
            }
            if (!ids.add(backend.backendId())) {
                throw duplicate("/backends/" + index + "/backendId", "后端 ID 重复", backend.backendId());
            }
            copy.add(backend);
        }
        copy.sort(Comparator.comparing(FixtureBackend::backendId));
        this.backends = List.copyOf(copy);
    }

    public List<String> backendIds() {
        return backends.stream().map(FixtureBackend::backendId).toList();
    }

    public List<FixtureBackend> backends() {
        return backends;
    }

    public FixtureBackend find(String backendId) {
        return backends.stream().filter(backend -> backend.backendId().equals(backendId)).findFirst().orElse(null);
    }

    private static BackendException inputInvalid(String fieldPath, String message) {
        return new BackendException("AICL-BACKEND-INPUT-INVALID", fieldPath, message);
    }

    private static BackendException duplicate(String fieldPath, String message, String backendId) {
        return new BackendException("AICL-BACKEND-DUPLICATE", fieldPath, message, backendId, null, null, null);
    }
}
