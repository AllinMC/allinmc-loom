package cn.allinmc.loom.engine;

/** 校验 Fabric 来源记录并生成不含绝对路径的诊断。 */
public final class FabricProvenanceVerifier {
    private FabricProvenanceVerifier() {
    }

    public static void verify(FabricProvenanceRecord record) {
        if (record == null) {
            throw new FabricExecutionException("AICL-FABRIC-PROVENANCE", "/record", "来源记录不能为空");
        }
        verifyFields(record.declaredDigest(), record.actualDigest(), record.verificationStage());
    }

    public static void verify(cn.allinmc.loom.model.FabricProvenanceRecord record) {
        if (record == null) {
            throw new FabricExecutionException("AICL-FABRIC-PROVENANCE", "/record", "来源记录不能为空");
        }
        verifyFields(record.declaredDigest(), record.actualDigest(), record.verificationStage());
    }

    private static void verifyFields(String declaredDigest, String actualDigest, String verificationStage) {
        if (!declaredDigest.equalsIgnoreCase(actualDigest)) {
            throw new FabricExecutionException(
                    "AICL-FABRIC-PROVENANCE",
                    "/provenance",
                    "来源记录字段失配：declaredDigest、actualDigest、verificationStage");
        }
        if (verificationStage.isBlank()) {
            throw new FabricExecutionException(
                    "AICL-FABRIC-PROVENANCE", "/verificationStage", "验证阶段不能为空");
        }
    }
}
