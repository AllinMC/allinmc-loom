package cn.allinmc.loom.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JDK Fabric 执行期传输边界")
class JdkFabricExecutionTransportTest {
    private static final URI OFFICIAL_URI = URI.create("https://meta.fabricmc.net/data");
    private static final URI URI_WITH_TOKEN = URI.create("https://meta.fabricmc.net/data?token=secret");

    @Test
    @DisplayName("传输层拒绝携带查询参数的地址且不回显参数")
    void rejectsQueryWithoutLeakingIt() {
        FakeHttpClient client = new FakeHttpClient(response(200, "ok", 2));
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(client, Duration.ofSeconds(1), 64);

        FabricExecutionException exception = assertThrows(FabricExecutionException.class,
                () -> transport.execute(URI_WITH_TOKEN));

        assertEquals("AICL-FABRIC-TRANSPORT-SOURCE", exception.code());
        assertTrue(!exception.getMessage().contains("token"), "诊断不得泄露查询参数");
        assertEquals(0, client.sendCount);
    }

    @Test
    @DisplayName("不得注入自动跟随重定向的 HTTP 客户端")
    void rejectsAutomaticRedirectClient() {
        FakeHttpClient client = new FakeHttpClient(response(200, "ok", 2), HttpClient.Redirect.NORMAL);
        FabricExecutionException exception = assertThrows(FabricExecutionException.class,
                () -> new JdkFabricExecutionTransport(client, Duration.ofSeconds(1), 64));
        assertEquals("AICL-FABRIC-TRANSPORT-CONFIG", exception.code());
        assertEquals(0, client.sendCount);
    }

    @Test
    @DisplayName("响应体超过请求上限时应在内存增长前稳定失败")
    void responseBodyLimitIsEnforcedWhileReading() {
        FakeHttpClient client = new FakeHttpClient(response(200, "0123456789", 10));
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(
                client, Duration.ofSeconds(1), 64);

        FabricExecutionException exception = assertThrows(
                FabricExecutionException.class,
                () -> transport.execute(OFFICIAL_URI, 4));

        assertEquals("AICL-FABRIC-TRANSPORT-SIZE", exception.code(), "响应上限失败必须使用稳定诊断");
        assertTrue(!exception.getMessage().contains("token"), "诊断不得泄露查询参数");
    }

    @Test
    @DisplayName("非成功状态应转换为稳定传输异常且不暴露完整地址")
    void nonSuccessStatusIsStableAndSanitized() {
        FakeHttpClient client = new FakeHttpClient(response(503, "failure", 7));
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(
                client, Duration.ofSeconds(1), 64);

        FabricExecutionException exception = assertThrows(
                FabricExecutionException.class,
                () -> transport.execute(OFFICIAL_URI));

        assertEquals("AICL-FABRIC-TRANSPORT-HTTP", exception.code(), "非成功状态必须使用稳定诊断");
        assertTrue(!exception.getMessage().contains("https://"), "诊断不得泄露完整 URL");
        assertEquals(OFFICIAL_URI, client.lastRequest.uri(), "请求仍应保留原始地址供 HTTP 客户端使用");
    }

    @Test
    @DisplayName("默认传输不得自动跟随重定向，重定向响应交给上层控制")
    void redirectIsReturnedWithoutAutomaticFollow() {
        URI target = URI.create("https://meta.fabricmc.net/next");
        FakeHttpClient client = new FakeHttpClient(redirectResponse(target));
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(
                client, Duration.ofSeconds(1), 64);

        FabricTransportResponse response = transport.execute(OFFICIAL_URI);

        assertEquals(302, response.statusCode(), "重定向状态必须保留");
        assertEquals(target, response.redirectLocation(), "重定向目标必须交给上层处理");
        assertEquals(1, client.sendCount, "传输层不得自动发起第二次请求");
    }

    @Test
    @DisplayName("下载器显式大上限应接受超过默认 1024 字节的合法内存响应")
    void downloaderExplicitLimitAcceptsLargerResponse() {
        byte[] body = new byte[2048];
        FabricExecutionTransport transport = new FabricExecutionTransport() {
            @Override
            public FabricTransportResponse execute(URI uri) {
                return FabricTransportResponse.ok(body);
            }
        };
        FabricArtifactDownloadRequest request = new FabricArtifactDownloadRequest(
                URI.create("https://piston-data.mojang.com/object.jar"), body.length, null, null);

        byte[] actual = new FabricArtifactDownloader(transport, 4096).download(request);

        assertArrayEquals(body, actual, "显式下载器上限应覆盖默认测试上限");
    }

    @Test
    @DisplayName("正式构件传输允许服务端大小的声明且仍执行请求上限和全局上限")
    void acceptsPinnedServerSizeWithoutRemovingTransportLimits() {
        URI server = URI.create("https://piston-data.mojang.com/test/server.jar");
        long pinnedServerBytes = 56_327_581L;
        // 只模拟响应头以覆盖传输预算；完整字节与摘要仍由下载器分别验证。
        var official = JdkFabricExecutionTransport.forOfficialArtifacts(
                new FakeHttpClient(response(200, "", pinnedServerBytes)));
        assertEquals(pinnedServerBytes, official.execute(server, pinnedServerBytes).declaredLength());

        var perRequest = JdkFabricExecutionTransport.forOfficialArtifacts(
                new FakeHttpClient(response(200, "", pinnedServerBytes)));
        var requestLimit = assertThrows(FabricExecutionException.class,
                () -> perRequest.execute(server, pinnedServerBytes - 1));
        assertEquals("AICL-FABRIC-TRANSPORT-SIZE", requestLimit.code());

        long overLimit = 64L * 1024 * 1024 + 1;
        var oversized = JdkFabricExecutionTransport.forOfficialArtifacts(
                new FakeHttpClient(response(200, "", overLimit)));
        var artifactLimit = assertThrows(FabricExecutionException.class,
                () -> oversized.execute(server, overLimit));
        assertEquals("AICL-FABRIC-TRANSPORT-SIZE", artifactLimit.code());
    }

    @Test
    @DisplayName("正式构件失败保留受控主机和可信传输分类，不传播原始异常")
    void reportsOnlySafeArtifactTransportDiagnostics() {
        URI server = URI.create("https://piston-data.mojang.com/opaque-diagnostic-test/server.jar");
        for (String code : List.of("AICL-FABRIC-TRANSPORT-SIZE", "unsafe-code-canary")) {
            var downloader = new FabricArtifactDownloader(uri -> {
                throw new FabricExecutionException(code, "/unsafe-field-canary", "unsafe-message-canary");
            });
            var error = assertThrows(FabricArtifactDownloadException.class, () -> downloader.download(server));
            assertEquals("AICL-FABRIC-ARTIFACT-TRANSPORT", error.code());
            assertEquals("transport", error.fieldPath());
            assertTrue(error.getMessage().contains("piston-data.mojang.com"), "保留已验证的来源主机");
            assertTrue(error.getMessage().contains(code.startsWith("AICL-") ? code : "未分类"), "保留受控原因分类");
            assertTrue(!error.getMessage().contains("opaque-diagnostic-test")
                    && !error.getMessage().contains("canary") && error.getCause() == null, "没有原始 URI、字段或异常泄漏");
        }
    }

    @Test
    @DisplayName("正式构件 I/O 失败只重发一次相同的受控 GET")
    void officialTransportRetriesOnceOnIo() {
        FakeHttpClient transientFailure = new FakeHttpClient(response(200, "ok", 2));
        transientFailure.ioFailures = 1;
        var recovered = JdkFabricExecutionTransport.forOfficialArtifacts(transientFailure).execute(OFFICIAL_URI, 2);
        assertEquals(2, recovered.declaredLength());
        assertEquals(2, transientFailure.sendCount);
        assertEquals(OFFICIAL_URI, transientFailure.lastRequest.uri());
        assertEquals("GET", transientFailure.lastRequest.method());
        assertEquals(HttpClient.Version.HTTP_1_1, transientFailure.lastRequest.version().orElseThrow());

        FakeHttpClient persistentFailure = new FakeHttpClient(response(200, "ok", 2));
        persistentFailure.ioFailures = 2;
        var exhausted = assertThrows(FabricExecutionException.class,
                () -> JdkFabricExecutionTransport.forOfficialArtifacts(persistentFailure).execute(OFFICIAL_URI, 2));
        assertEquals("AICL-FABRIC-TRANSPORT-IO", exhausted.code());
        assertEquals(2, persistentFailure.sendCount);
    }

    @Test
    @DisplayName("正式构件重发也必须遵守声明大小，HTTP 状态和中断都不触发重发")
    void officialRetryCannotBypassGuards() {
        FakeHttpClient oversized = new FakeHttpClient(response(200, "large", 5));
        oversized.ioFailures = 1;
        var size = assertThrows(FabricExecutionException.class,
                () -> JdkFabricExecutionTransport.forOfficialArtifacts(oversized).execute(OFFICIAL_URI, 2));
        assertEquals("AICL-FABRIC-TRANSPORT-SIZE", size.code());
        assertEquals(2, oversized.sendCount);

        FakeHttpClient badStatus = new FakeHttpClient(response(404, "", 0));
        var status = assertThrows(FabricExecutionException.class,
                () -> JdkFabricExecutionTransport.forOfficialArtifacts(badStatus).execute(OFFICIAL_URI, 2));
        assertEquals("AICL-FABRIC-TRANSPORT-HTTP", status.code());
        assertEquals(1, badStatus.sendCount);

        FakeHttpClient interrupted = new FakeHttpClient(true);
        try {
            var cancelled = assertThrows(FabricExecutionException.class,
                    () -> JdkFabricExecutionTransport.forOfficialArtifacts(interrupted).execute(OFFICIAL_URI, 2));
            assertEquals("AICL-FABRIC-TRANSPORT-INTERRUPTED", cancelled.code());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, interrupted.sendCount);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("HTTP 请求中断时应返回稳定诊断并恢复中断标记")
    void interruptedRequestIsStableAndRestoresFlag() {
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(
                new FakeHttpClient(true), Duration.ofSeconds(1), 64);

        try {
            FabricExecutionException exception = assertThrows(
                    FabricExecutionException.class,
                    () -> transport.execute(OFFICIAL_URI));
            assertEquals("AICL-FABRIC-TRANSPORT-INTERRUPTED", exception.code(), "中断必须使用稳定诊断");
            assertTrue(Thread.currentThread().isInterrupted(), "中断标记必须恢复");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("传输层只接受 HTTPS 地址")
    void onlyHttpsIsAllowed() {
        JdkFabricExecutionTransport transport = new JdkFabricExecutionTransport(
                new FakeHttpClient(response(200, "ok", 2)), Duration.ofSeconds(1), 64);

        FabricExecutionException exception = assertThrows(
                FabricExecutionException.class,
                () -> transport.execute(URI.create("http://meta.fabricmc.net/data")));

        assertEquals("AICL-FABRIC-TRANSPORT-SOURCE", exception.code(), "非 HTTPS 地址必须被拒绝");
    }

    private static FakeHttpResponse response(int status, String body, long length) {
        return new FakeHttpResponse(status, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                Map.of("Content-Length", List.of(Long.toString(length))), null);
    }

    private static FakeHttpResponse redirectResponse(URI target) {
        return new FakeHttpResponse(302, new ByteArrayInputStream(new byte[0]),
                Map.of("Location", List.of(target.toString())), null);
    }

    private static final class FakeHttpClient extends HttpClient {
        private final FakeHttpResponse response;
        private final boolean interrupt;
        private final Redirect redirect;
        private HttpRequest lastRequest;
        private int sendCount;
        private int ioFailures;

        private FakeHttpClient(FakeHttpResponse response) {
            this(response, Redirect.NEVER);
        }

        private FakeHttpClient(FakeHttpResponse response, Redirect redirect) {
            this.response = response;
            this.redirect = redirect;
            this.interrupt = false;
        }

        private FakeHttpClient(boolean interrupt) {
            this.response = null;
            this.redirect = Redirect.NEVER;
            this.interrupt = interrupt;
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.of(Duration.ofSeconds(1));
        }

        @Override
        public Redirect followRedirects() {
            return redirect;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            try {
                return SSLContext.getDefault();
            } catch (NoSuchAlgorithmException exception) {
                throw new AssertionError(exception);
            }
        }

        @Override
        public SSLParameters sslParameters() {
            return new SSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                throws IOException, InterruptedException {
            lastRequest = request;
            sendCount++;
            if (sendCount <= ioFailures) {
                throw new IOException("测试传输失败");
            }
            if (interrupt) {
                throw new InterruptedException("测试中断");
            }
            return (HttpResponse<T>) response;
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException("测试不支持异步请求"));
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException("测试不支持异步请求"));
        }
    }

    private static final class FakeHttpResponse implements HttpResponse<InputStream> {
        private final int statusCode;
        private final InputStream body;
        private final Map<String, List<String>> headers;
        private final URI uri;

        private FakeHttpResponse(
                int statusCode, InputStream body, Map<String, List<String>> headers, URI uri) {
            this.statusCode = statusCode;
            this.body = body;
            this.headers = headers;
            this.uri = uri;
        }

        @Override
        public int statusCode() {
            return statusCode;
        }

        @Override
        public HttpRequest request() {
            return null;
        }

        @Override
        public Optional<HttpResponse<InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public java.net.http.HttpHeaders headers() {
            return java.net.http.HttpHeaders.of(headers, (name, value) -> true);
        }

        @Override
        public InputStream body() {
            return body;
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return uri;
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
