package cn.allinmc.loom.engine;

import java.net.URI;

/** Fabric 执行期受控传输边界。 */
public interface FabricExecutionTransport {
    FabricTransportResponse execute(URI uri);

    /**
     * 按本次请求的响应上限执行请求；旧式传输实现默认沿用自身限制。
     *
     * @param uri 请求地址
     * @param maxResponseBytes 本次请求允许读取的最大响应字节数
     * @return 传输响应
     */
    default FabricTransportResponse execute(URI uri, long maxResponseBytes) {
        return execute(uri);
    }
}
