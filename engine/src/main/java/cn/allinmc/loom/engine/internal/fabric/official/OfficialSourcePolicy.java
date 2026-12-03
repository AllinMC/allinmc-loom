package cn.allinmc.loom.engine.internal.fabric.official;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** 官方传输的主机集合、共同地址约束及重定向状态判定。 */
public final class OfficialSourcePolicy {
    /** Mojang 版本/清单元数据主机。 */
    public static final Set<String> MOJANG_METADATA = Set.of("piston-meta.mojang.com", "launchermeta.mojang.com");
    /** Mojang 游戏与资源下载主机。 */
    public static final Set<String> MOJANG_GAME = Set.of("piston-data.mojang.com", "resources.download.minecraft.net");
    /** Mojang 依赖库主机。 */
    public static final Set<String> MOJANG_LIBRARIES = Set.of("libraries.minecraft.net");
    /** Fabric 元数据主机。 */
    public static final Set<String> FABRIC_META = Set.of("meta.fabricmc.net");
    /** Fabric Maven 仓库主机。 */
    public static final Set<String> FABRIC_MAVEN = Set.of("maven.fabricmc.net");
    /** 可下载构件的主机全集（不含仅元数据的 launchermeta）。 */
    public static final Set<String> ARTIFACTS = Set.of(
            "piston-data.mojang.com", "piston-meta.mojang.com", "resources.download.minecraft.net",
            "libraries.minecraft.net", "meta.fabricmc.net", "maven.fabricmc.net");

    private static final Set<String> TRANSPORT = Set.of(
            "piston-data.mojang.com", "piston-meta.mojang.com", "launchermeta.mojang.com",
            "resources.download.minecraft.net", "libraries.minecraft.net", "meta.fabricmc.net", "maven.fabricmc.net");

    private OfficialSourcePolicy() {
    }

    public static boolean isTransportUri(URI uri) {
        return allows(uri, TRANSPORT);
    }

    public static boolean allows(URI uri, Set<String> hosts) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return false;
        }
        String authority = uri.getRawAuthority();
        if (!authority.equalsIgnoreCase(uri.getHost()) && !authority.equalsIgnoreCase(uri.getHost() + ":443")) {
            return false;
        }
        String path = uri.getRawPath();
        return path != null && path.startsWith("/") && path.indexOf('%') < 0 && uri.normalize().equals(uri);
    }

    public static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }
}
