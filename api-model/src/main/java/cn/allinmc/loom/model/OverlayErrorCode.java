package cn.allinmc.loom.model;

/** Source Overlay 的稳定错误码。 */
public enum OverlayErrorCode {
    ROOT_MISSING("AICL-OVERLAY-ROOT-MISSING"),
    PATH_ESCAPE("AICL-OVERLAY-PATH-ESCAPE"),
    DUPLICATE("AICL-OVERLAY-DUPLICATE"),
    FQCN_COLLISION("AICL-OVERLAY-FQCN-COLLISION"),
    METADATA_COLLISION("AICL-OVERLAY-METADATA-COLLISION"),
    READ_FAILURE("AICL-OVERLAY-READ-FAILURE");

    private final String value;

    OverlayErrorCode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
