package cn.allinmc.loom.model;

/** 通过整图校验后的只读计划。修改访问器返回的字节数组不会改变计划。 */
public interface BuildPlan {
    /** 调用方提供的标识，不参与正文摘要。 */
    String planId();

    /** 规范正文字节的 SHA-256，以小写十六进制表示。 */
    String planSha256();

    /** 返回正文对象的规范 UTF-8 字节副本，不含调用标识或计划摘要。 */
    byte[] contentBytes();

    /** 返回完整 JSON 的规范 UTF-8 字节副本，包括正文、调用标识和计划摘要。 */
    byte[] jsonBytes();
}
