package cn.allinmc.loom.model;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** 元数据中声明的不可变构件坐标、来源和摘要。 */
public record Artifact(String coordinate, long size, String sha1, String channel, String url) {
    public Artifact(String coordinate, long size, String sha1) {
        this(coordinate, size, sha1, null, null);
    }

    public Artifact(String coordinate, long size, String sha1, String channel) {
        this(coordinate, size, sha1, channel, null);
    }

    public Artifact {
        coordinate = required(coordinate, "coordinate");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数");
        }
        sha1 = required(sha1, "sha1").toLowerCase(Locale.ROOT);
        if (!sha1.matches("[0-9a-f]{40}")) {
            throw new IllegalArgumentException("sha1 必须是 40 位十六进制摘要");
        }
        if (channel != null && channel.isBlank()) {
            throw new IllegalArgumentException("channel 不能为空字符串");
        }
        if (url != null) {
            if (url.isBlank()) {
                throw new IllegalArgumentException("url 不能为空字符串");
            }
            validateUrl(url);
        }
    }

    private static void validateUrl(String value) {
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("url 必须是带主机的 HTTP(S) 地址");
            }
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("url 必须是合法地址", exception);
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
