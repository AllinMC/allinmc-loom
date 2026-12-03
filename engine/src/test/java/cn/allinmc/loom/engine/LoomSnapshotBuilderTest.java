package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import cn.allinmc.loom.model.LoomSnapshot;
import cn.allinmc.loom.model.LoomValidationException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LoomSnapshotBuilderTest {
    @Test
    @DisplayName("快照应复制输入列表并拒绝外部修改")
    void snapshotCopiesInputLists() {
        List<String> loaderIds = new ArrayList<>(List.of("fabric"));

        LoomSnapshot snapshot = validSnapshot(loaderIds);
        loaderIds.add("forge");

        assertEquals(1, snapshot.loaders().size(), "快照不应受外部 Loader 列表修改影响");
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.loaders().add(snapshot.loaders().get(0)),
                "快照 Loader 列表应不可修改");
    }

    @Test
    @DisplayName("映射选项应按键排序并拒绝修改")
    void mappingOptionsAreSortedAndImmutable() {
        Map<String, String> firstOptions = new LinkedHashMap<>();
        firstOptions.put("zeta", "3");
        firstOptions.put("alpha", "1");
        firstOptions.put("middle", "2");
        Map<String, String> secondOptions = new LinkedHashMap<>();
        secondOptions.put("middle", "2");
        secondOptions.put("zeta", "3");
        secondOptions.put("alpha", "1");

        LoomSnapshot first = snapshotWithOptions(firstOptions);
        LoomSnapshot second = snapshotWithOptions(secondOptions);

        assertEquals(List.of("alpha", "middle", "zeta"), new ArrayList<>(first.mappings().options().keySet()));
        assertEquals(
                new ArrayList<>(first.mappings().options().keySet()),
                new ArrayList<>(second.mappings().options().keySet()),
                "输入插入顺序变化不应改变快照遍历顺序");
        assertThrows(
                UnsupportedOperationException.class,
                () -> first.mappings().options().put("new", "4"),
                "映射选项快照应不可修改");
    }

    @Test
    @DisplayName("无效并发值应返回稳定错误码和字段路径")
    void invalidConcurrencyReportsStableLocation() {
        LoomValidationException exception =
                assertThrows(
                        LoomValidationException.class,
                        () -> LoomSnapshotBuilder.build(
                                "1.21.1",
                                List.of("fabric"),
                                true,
                                0,
                                3,
                                1,
                                false,
                                "auto",
                                Map.of(),
                                List.of(),
                                true));

        assertEquals("AICL-EXECUTION-CONCURRENCY-INVALID", exception.errorCode().value());
        assertEquals("loom.execution.maxWorkers", exception.fieldPath());
    }

    private static LoomSnapshot snapshotWithOptions(Map<String, String> options) {
        return LoomSnapshotBuilder.build(
                "1.21.1", List.of("fabric"), true, 8, 3, 1, false, "auto", options, List.of(), true);
    }

    private static LoomSnapshot validSnapshot(List<String> loaderIds) {
        return LoomSnapshotBuilder.build(
                "1.21.1", loaderIds, true, 8, 3, 1, false, "auto", Map.of(), List.of(), true);
    }
}
