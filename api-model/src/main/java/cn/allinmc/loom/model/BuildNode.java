package cn.allinmc.loom.model;

import java.util.Objects;

/** 单个目标上的构建节点。标识与输入是否符合目标计划，由图校验器核对。 */
public record BuildNode(String id, String targetId, Target target, BuildNodeType type, Inputs inputs) {
    public BuildNode {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(inputs, "inputs");
    }

    /** 节点所属目标的完整身份；后端缺失时两字段均为空引用，与两个空字符串不同。 */
    public record Target(
            String recordId,
            String minecraftVersion,
            LoaderId loaderId,
            String loaderVersion,
            String backendId,
            String backendProfileVersion,
            PlannerMappingIdentity mappingIdentity) {
        public Target {
            Objects.requireNonNull(recordId, "recordId");
            Objects.requireNonNull(minecraftVersion, "minecraftVersion");
            Objects.requireNonNull(loaderId, "loaderId");
            Objects.requireNonNull(loaderVersion, "loaderVersion");
            Objects.requireNonNull(mappingIdentity, "mappingIdentity");
            if ((backendId == null) != (backendProfileVersion == null)) {
                throw new IllegalArgumentException("后端标识和配置版本必须同时存在或同时缺失");
            }
        }

        /** 供展示和诊断使用，不能用来判定两个节点属于同一目标。 */
        public String displayId() {
            return loaderId.value() + "-" + minecraftVersion;
        }
    }

    /** 请求所用的数据库快照身份。 */
    public record Database(int schema, String snapshotId, String contentSha256) {
        public Database {
            Objects.requireNonNull(snapshotId, "snapshotId");
            Objects.requireNonNull(contentSha256, "contentSha256");
        }
    }

    /** 节点的具名输入事实；各角色的版本要求与可用候选分别保留，不代表已选择工具链。 */
    public record Inputs(
            Database database,
            String overlaySha256,
            JavaRoleRequirements javaRequirements,
            JavaAvailability javaAvailability) {
        public Inputs {
            Objects.requireNonNull(database, "database");
            Objects.requireNonNull(overlaySha256, "overlaySha256");
            Objects.requireNonNull(javaRequirements, "javaRequirements");
            Objects.requireNonNull(javaAvailability, "javaAvailability");
        }
    }
}
