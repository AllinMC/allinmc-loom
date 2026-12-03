package cn.allinmc.loom.model;

import java.util.Objects;

/** Source Overlay 解析失败时抛出的稳定异常。 */
public final class OverlayException extends RuntimeException {
    private final OverlayErrorCode errorCode;
    private final SourceLayer layer;
    private final String rootIdentity;
    private final String logicalPath;
    private final String fieldPath;

    /** 保留旧调用形态，并将未提供的上下文标记为空。 */
    public OverlayException(OverlayErrorCode errorCode, String fieldPath, String message) {
        this(errorCode, null, null, null, fieldPath, message);
    }

    public OverlayException(
            OverlayErrorCode errorCode,
            SourceLayer layer,
            String rootIdentity,
            String logicalPath,
            String fieldPath,
            String message) {
        super(formatMessage(errorCode, layer, rootIdentity, logicalPath, fieldPath, message));
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.layer = layer;
        this.rootIdentity = rootIdentity;
        this.logicalPath = logicalPath;
        this.fieldPath = fieldPath;
    }

    public OverlayErrorCode errorCode() {
        return errorCode;
    }

    public SourceLayer layer() {
        return layer;
    }

    public String rootIdentity() {
        return rootIdentity;
    }

    public String logicalPath() {
        return logicalPath;
    }

    public String fieldPath() {
        return fieldPath;
    }

    private static String formatMessage(
            OverlayErrorCode errorCode,
            SourceLayer layer,
            String rootIdentity,
            String logicalPath,
            String fieldPath,
            String message) {
        StringBuilder context = new StringBuilder();
        appendContext(context, layer == null ? null : "层=" + layer.value());
        appendContext(context, rootIdentity == null ? null : "根=" + rootIdentity);
        appendContext(context, logicalPath == null ? null : "路径=" + logicalPath);
        appendContext(context, fieldPath == null ? null : "字段=" + fieldPath);
        return "[" + errorCode.value() + "] "
                + (context.isEmpty() ? "" : context + "：") + message;
    }

    private static void appendContext(StringBuilder context, String value) {
        if (value == null) {
            return;
        }
        if (!context.isEmpty()) {
            context.append(", ");
        }
        context.append(value);
    }
}
