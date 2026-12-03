package cn.allinmc.loom.engine;

import java.net.URI;
import java.util.Arrays;

/** 传输层响应的不可变值。 */
public final class FabricTransportResponse {
    private final int statusCode;
    private final byte[] bytes;
    private final long declaredLength;
    private final URI redirectLocation;

    private FabricTransportResponse(int statusCode, byte[] bytes, long declaredLength, URI redirectLocation) {
        this.statusCode = statusCode;
        this.bytes = bytes == null ? new byte[0] : Arrays.copyOf(bytes, bytes.length);
        this.declaredLength = declaredLength;
        this.redirectLocation = redirectLocation;
    }

    public static FabricTransportResponse ok(byte[] bytes) {
        return withLength(200, bytes, bytes == null ? 0 : bytes.length);
    }

    public static FabricTransportResponse withLength(int statusCode, byte[] bytes, long declaredLength) {
        return new FabricTransportResponse(statusCode, bytes, declaredLength, null);
    }

    public static FabricTransportResponse status(int statusCode) {
        return new FabricTransportResponse(statusCode, new byte[0], 0, null);
    }

    public static FabricTransportResponse redirect(URI location) {
        return redirect(302, location);
    }

    public static FabricTransportResponse redirect(int statusCode, URI location) {
        if (statusCode < 300 || statusCode >= 400) {
            throw new IllegalArgumentException("重定向状态码必须位于 300 到 399 之间");
        }
        return new FabricTransportResponse(statusCode, new byte[0], 0, location);
    }

    public int statusCode() {
        return statusCode;
    }

    public int status() {
        return statusCode;
    }

    public byte[] bytes() {
        return Arrays.copyOf(bytes, bytes.length);
    }

    public byte[] body() {
        return bytes();
    }

    public long declaredLength() {
        return declaredLength;
    }

    public URI redirectLocation() {
        return redirectLocation;
    }

    public URI redirect() {
        return redirectLocation;
    }
}
