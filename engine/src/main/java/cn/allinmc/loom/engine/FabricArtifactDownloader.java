package cn.allinmc.loom.engine;

import cn.allinmc.loom.engine.internal.fabric.official.OfficialSourcePolicy;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** 在调用边界下载并验证 Fabric 构件字节。 */
public final class FabricArtifactDownloader {
    public static final long MAX_BYTES = 1024L;
    private static final int MAX_REDIRECTS = 5;
    private final FabricExecutionTransport transport;
    private final long maxBytes;

    public FabricArtifactDownloader(FabricExecutionTransport transport) {
        this(transport, MAX_BYTES);
    }

    public FabricArtifactDownloader(FabricExecutionTransport transport, long maxBytes) {
        if (transport == null) {
            throw failure("AICL-FABRIC-ARTIFACT-SOURCE", "transport", "传输层不能为空");
        }
        if (maxBytes <= 0) {
            throw failure("AICL-FABRIC-ARTIFACT-SIZE", "maxBytes", "下载器大小上限必须为正数");
        }
        this.transport = transport;
        this.maxBytes = maxBytes;
    }

    public byte[] download(FabricArtifactDownloadRequest request) {
        if (request == null) {
            throw failure("AICL-FABRIC-ARTIFACT-SOURCE", "request", "下载请求不能为空");
        }
        return download(request.uri(), request.expectedLength(), request.expectedSha1(), request.expectedSha256());
    }

    /** 下载没有预先长度或摘要声明的受控构件，调用方仍会获得长度上限和响应完整性保护。 */
    public byte[] download(URI uri) {
        return download(uri, -1, null, null);
    }

    private byte[] download(URI uri, long expectedLength, String expectedSha1, String expectedSha256) {
        if (expectedLength > maxBytes) {
            throw failure("AICL-FABRIC-ARTIFACT-SIZE", "expectedLength", "构件超过大小上限");
        }
        long requestLimit = expectedLength < 0 ? maxBytes : Math.min(maxBytes, expectedLength);
        URI current = controlled(uri, "uri");
        Set<URI> visited = new HashSet<>();
        FabricTransportResponse response = null;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (!visited.add(current)) {
                throw failure("AICL-FABRIC-ARTIFACT-SOURCE", "redirect", "检测到重定向循环");
            }
            try {
                response = transport.execute(current, requestLimit);
            } catch (FabricExecutionException exception) {
                String reason = switch (exception.code()) {
                    case "AICL-FABRIC-TRANSPORT-CONFIG", "AICL-FABRIC-TRANSPORT-SOURCE", "AICL-FABRIC-TRANSPORT-INTERRUPTED",
                            "AICL-FABRIC-TRANSPORT-IO", "AICL-FABRIC-TRANSPORT-HTTP", "AICL-FABRIC-TRANSPORT-SIZE" -> exception.code();
                    default -> "未分类";
                };
                throw failure("AICL-FABRIC-ARTIFACT-TRANSPORT", "transport",
                        "构件传输失败（" + current.getHost().toLowerCase(Locale.ROOT) + "：" + reason + "）");
            }
            if (response == null) {
                throw failure("AICL-FABRIC-ARTIFACT-HTTP", "response", "传输层响应不能为空");
            }
            if (OfficialSourcePolicy.isRedirect(response.statusCode())) {
                URI location = response.redirectLocation();
                if (location == null) {
                    throw failure("AICL-FABRIC-ARTIFACT-SOURCE", "redirect", "redirect 缺少目标地址");
                }
                URI next = current.resolve(location);
                if (!isControlled(next) || !uri.getHost().equalsIgnoreCase(next.getHost())) {
                    throw failure("AICL-FABRIC-ARTIFACT-SOURCE", "redirect", "redirect 越出构件的受控官方 HTTPS 来源");
                }
                current = next;
                continue;
            }
            break;
        }
        if (response == null || response.statusCode() != 200) {
            throw failure("AICL-FABRIC-ARTIFACT-HTTP", "status", "构件来源返回非成功状态");
        }
        byte[] bytes = response.bytes();
        if (response.declaredLength() > maxBytes || bytes.length > requestLimit) {
            throw failure("AICL-FABRIC-ARTIFACT-SIZE", "response", "响应超过大小上限");
        }
        if (response.declaredLength() < -1
                || (response.declaredLength() >= 0 && response.declaredLength() != bytes.length)) {
            throw failure("AICL-FABRIC-ARTIFACT-LENGTH", "response.declaredLength", "响应声明长度与实际长度不一致");
        }
        if (expectedLength >= 0 && expectedLength != bytes.length) {
            throw failure("AICL-FABRIC-ARTIFACT-LENGTH", "expectedLength", "构件长度与声明不一致");
        }
        if (expectedSha1 != null && !expectedSha1.equals(digest("SHA-1", bytes))) {
            throw failure("AICL-FABRIC-ARTIFACT-SHA1", "expectedSha1", "构件 SHA-1 与声明不一致");
        }
        if (expectedSha256 != null && !expectedSha256.equals(digest("SHA-256", bytes))) {
            throw failure("AICL-FABRIC-ARTIFACT-SHA256", "expectedSha256", "构件 SHA-256 与声明不一致");
        }
        return bytes;
    }

    private static URI controlled(URI uri, String path) {
        if (!isControlled(uri)) {
            throw failure("AICL-FABRIC-ARTIFACT-SOURCE", path, "来源必须是受控官方 HTTPS 地址");
        }
        return uri;
    }

    private static boolean isControlled(URI uri) {
        return OfficialSourcePolicy.allows(uri, OfficialSourcePolicy.ARTIFACTS);
    }

    private static String digest(String algorithm, byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance(algorithm).digest(bytes);
            StringBuilder value = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                value.append(String.format(Locale.ROOT, "%02x", item));
            }
            return value.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw failure("AICL-FABRIC-ARTIFACT-DIGEST", "digest", "运行时不支持摘要算法", exception);
        }
    }

    private static FabricArtifactDownloadException failure(String code, String path, String message) {
        return new FabricArtifactDownloadException(code, path, message);
    }

    private static FabricArtifactDownloadException failure(
            String code, String path, String message, Throwable cause) {
        return new FabricArtifactDownloadException(code, path, message, cause);
    }
}
