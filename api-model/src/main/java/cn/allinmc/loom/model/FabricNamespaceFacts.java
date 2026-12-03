package cn.allinmc.loom.model;

/** 输入构件和映射目标的实际命名空间事实。 */
public record FabricNamespaceFacts(String inputNamespace, String targetNamespace, boolean sameNamespace) {
    public FabricNamespaceFacts {
        inputNamespace = FabricModelSupport.namespace(inputNamespace, "inputNamespace");
        targetNamespace = FabricModelSupport.namespace(targetNamespace, "targetNamespace");
        if (sameNamespace != inputNamespace.equals(targetNamespace)) {
            throw new IllegalArgumentException("sameNamespace 与命名空间事实不一致");
        }
    }

    public boolean isSameNamespace() {
        return sameNamespace;
    }

    public String canonicalProjection() {
        return "input=" + inputNamespace + ",target=" + targetNamespace + ",same=" + sameNamespace;
    }
}
