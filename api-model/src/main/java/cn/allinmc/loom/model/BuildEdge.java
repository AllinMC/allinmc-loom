package cn.allinmc.loom.model;

import java.util.Objects;

/** 从直接前置节点指向消费节点的边，理由记录两端节点类型组成的规则标识。 */
public record BuildEdge(String from, String to, String reason) {
    public BuildEdge {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(reason, "reason");
    }
}
