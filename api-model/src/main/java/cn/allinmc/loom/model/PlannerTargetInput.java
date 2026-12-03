package cn.allinmc.loom.model;

/** 把数据库记录与映射、Overlay、后端 fixture 绑定到一起的 Planner 输入。 */
public record PlannerTargetInput(
        String recordId,
        MappingResolutionDecision mapping,
        OverlayManifest overlay,
        BackendCapabilitySnapshot backend) {
    public PlannerTargetInput {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("recordId 不能为空");
        }
    }
}
