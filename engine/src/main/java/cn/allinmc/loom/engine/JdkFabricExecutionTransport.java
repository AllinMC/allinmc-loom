package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fabric.official.OfficialSourcePolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** 基于 JDK 公共 HTTP API 的 Fabric 执行期传输实现。 */
public final class JdkFabricExecutionTransport implements FabricExecutionTransport {
    public static final long DEFAULT_MAX_RESPONSE_BYTES = 16L * 1024L * 1024L;
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int BUFFER_SIZE = 8192;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final long maxResponseBytes;
    private final boolean retryIo;

    public JdkFabricExecutionTransport() {
        this(
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                DEFAULT_REQUEST_TIMEOUT,
                DEFAULT_MAX_RESPONSE_BYTES);
    }

    /** 正式构建与运行获取共享单件预算；各调用仍能声明更小的请求上限。 */
    public static JdkFabricExecutionTransport forOfficialArtifacts() {
        return forOfficialArtifacts(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(DEFAULT_REQUEST_TIMEOUT)
                .build());
    }

    static JdkFabricExecutionTransport forOfficialArtifacts(HttpClient client) {
        return new JdkFabricExecutionTransport(client, DEFAULT_REQUEST_TIMEOUT, FabricSourceFacts.MAX_ARTIFACT_BYTES, true);
    }

    public JdkFabricExecutionTransport(HttpClient client, Duration requestTimeout, long maxResponseBytes) {
        this(client, requestTimeout, maxResponseBytes, false);
    }

    private JdkFabricExecutionTransport(HttpClient client, Duration requestTimeout, long maxResponseBytes, boolean retryIo) {
        if (client == null) {
            throw new FabricExecutionException(
                    "AICL-FABRIC-TRANSPORT-CONFIG", "/client", "HTTP 客户端不能为空");
        }
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw failure("AICL-FABRIC-TRANSPORT-CONFIG", "/client", "HTTP 客户端不得自动跟随重定向");
        }
        if (requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new FabricExecutionException(
                    "AICL-FABRIC-TRANSPORT-CONFIG", "/requestTimeout", "请求超时必须为正数");
        }
        validateLimit(maxResponseBytes, "/maxResponseBytes");
        this.client = client;
        this.requestTimeout = requestTimeout;
        this.maxResponseBytes = maxResponseBytes;
        this.retryIo = retryIo;
    }

    public JdkFabricExecutionTransport(HttpClient client, Duration requestTimeout) {
        this(client, requestTimeout, DEFAULT_MAX_RESPONSE_BYTES);
    }

    @Override
    public FabricTransportResponse execute(URI uri) {
        return execute(uri, maxResponseBytes);
    }

    @Override
    public FabricTransportResponse execute(URI uri, long requestMaxResponseBytes) {
        validateUri(uri);
        validateRequestLimit(requestMaxResponseBytes);
        long effectiveLimit = Math.min(maxResponseBytes, requestMaxResponseBytes);
        try {
            return executeRequest(uri, effectiveLimit, false);
        } catch (RecoverableIo exception) {
            if (!retryIo || Thread.currentThread().isInterrupted()) {
                throw exception;
            }
            // 重发同一个已校验的 GET，保留来源、TLS、超时和字节上限，只切换 HTTP 协议。
            return executeRequest(uri, effectiveLimit, true);
        }
    }

    private FabricTransportResponse executeRequest(URI uri, long effectiveLimit, boolean recovery) {
        HttpRequest request;
        try {
            var builder = HttpRequest.newBuilder(uri).timeout(requestTimeout).GET();
            if (recovery) {
                builder.version(HttpClient.Version.HTTP_1_1);
            }
            request = builder.build();
        } catch (RuntimeException exception) {
            throw failure("AICL-FABRIC-TRANSPORT-SOURCE", "/uri", "请求地址格式非法");
        }

        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw failure("AICL-FABRIC-TRANSPORT-INTERRUPTED", "/request", "HTTP 请求被中断");
        } catch (IOException exception) {
            throw new RecoverableIo("/request", "HTTP 请求失败");
        } catch (RuntimeException exception) {
            throw failure("AICL-FABRIC-TRANSPORT-IO", "/request", "HTTP 请求失败");
        }
        if (response == null) {
            throw failure("AICL-FABRIC-TRANSPORT-IO", "/response", "HTTP 响应不能为空");
        }

        int statusCode = response.statusCode();
        InputStream body = response.body();
        try {
            if (OfficialSourcePolicy.isRedirect(statusCode)) {
                URI location = redirectLocation(response);
                return FabricTransportResponse.redirect(statusCode, location);
            }
            if (statusCode != 200) {
                throw failure("AICL-FABRIC-TRANSPORT-HTTP", "/status", "HTTP 响应状态失败");
            }
            long declaredLength = declaredLength(response);
            if (declaredLength > effectiveLimit) {
                throw failure("AICL-FABRIC-TRANSPORT-SIZE", "/response", "HTTP 响应超过大小上限");
            }
            byte[] bytes = readLimited(body, effectiveLimit);
            return FabricTransportResponse.withLength(
                    statusCode,
                    bytes,
                    declaredLength >= 0 ? declaredLength : bytes.length);
        } catch (FabricExecutionException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new RecoverableIo("/response", "HTTP 响应读取失败");
        } finally {
            close(body);
        }
    }

    private static final class RecoverableIo extends FabricExecutionException {
        private static final long serialVersionUID = 1L;

        private RecoverableIo(String field, String message) {
            super("AICL-FABRIC-TRANSPORT-IO", field, message);
        }
    }

    private static void validateUri(URI uri) {
        if (!OfficialSourcePolicy.isTransportUri(uri)) {
            throw failure("AICL-FABRIC-TRANSPORT-SOURCE", "/uri", "请求地址必须是受控官方 HTTPS 来源");
        }
    }

    private static void validateLimit(long limit, String path) {
        if (limit <= 0 || limit > Integer.MAX_VALUE) {
            throw failure("AICL-FABRIC-TRANSPORT-CONFIG", path, "响应上限必须位于正整数范围内");
        }
    }

    private static void validateRequestLimit(long limit) {
        if (limit < 0 || limit > Integer.MAX_VALUE) {
            throw failure("AICL-FABRIC-TRANSPORT-CONFIG", "/requestMaxResponseBytes", "请求响应上限超出范围");
        }
    }

    private static long declaredLength(HttpResponse<InputStream> response) {
        List<String> values = response.headers().allValues("Content-Length");
        if (values.isEmpty()) {
            return -1L;
        }
        if (values.size() == 1 && values.get(0).matches("[0-9]{1,19}")) {
            try {
                return Long.parseLong(values.get(0));
            } catch (NumberFormatException exception) {
                throw failure("AICL-FABRIC-TRANSPORT-HTTP", "/response", "HTTP 声明长度超出范围");
            }
        }
        throw failure("AICL-FABRIC-TRANSPORT-HTTP", "/response", "HTTP 声明长度格式非法");
    }

    private static URI redirectLocation(HttpResponse<InputStream> response) {
        String value = response.headers().firstValue("Location").orElse(null);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw failure("AICL-FABRIC-TRANSPORT-REDIRECT", "/redirect", "HTTP 重定向地址格式非法");
        }
    }

    private static byte[] readLimited(InputStream input, long limit) throws IOException {
        if (input == null) {
            throw failure("AICL-FABRIC-TRANSPORT-IO", "/response", "HTTP 响应体为空");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) Math.min(limit, BUFFER_SIZE));
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > limit) {
                throw failure("AICL-FABRIC-TRANSPORT-SIZE", "/response", "HTTP 响应超过大小上限");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static void close(InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // 读取失败已经有稳定诊断，关闭失败不覆盖原始结果
        }
    }

    private static FabricExecutionException failure(String code, String path, String message) {
        return new FabricExecutionException(code, path, message);
    }
}
