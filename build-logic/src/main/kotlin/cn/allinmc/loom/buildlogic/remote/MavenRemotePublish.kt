package cn.allinmc.loom.buildlogic.remote

import java.net.URI
import org.gradle.api.GradleException

/**
 * 远程 Maven 发布的纯值解析与校验，与候选验证完全独立。
 *
 * 该对象只依赖项目属性和版本字符串，不触碰任何任务、配置或项目状态，
 * 因此可以在配置期安全求值并保持配置缓存兼容。正式入口是
 * `loom.remote-publish-root` / `loom.remote-publish-module` 约定插件。
 */
object MavenRemotePublish {
    const val ENABLE_PROPERTY = "loomRemotePublish"
    const val VERSION_PROPERTY = "loomRemoteVersion"
    const val USERNAME_PROPERTY = "wcpeUsername"
    const val PASSWORD_PROPERTY = "wcpePassword"
    const val RELEASE_URL_PROPERTY = "wcpeReleaseMavenUrl"
    const val SNAPSHOT_URL_PROPERTY = "wcpeSnapshotMavenUrl"
    const val PUBLISH_TASK = "publishRemote"
    const val REPOSITORY_NAME = "WcpeRemote"
    const val DEFAULT_RELEASE_URL = "https://repo.wcpe.top/repository/maven-releases/"
    const val DEFAULT_SNAPSHOT_URL = "https://repo.wcpe.top/repository/maven-snapshots/"

    /** 一次已解析的远程发布请求；[url] 为最终仓地址，[snapshot] 决定路由语义。 */
    data class Request(val version: String, val snapshot: Boolean, val url: URI, val username: String, val password: String)

    /**
     * 远程发布是否真正启用。
     *
     * 只有显式 `-PloomRemotePublish=true` 才视为启用；`false`、缺省或任何其它取值一律不算。
     * 候选模式（`loomMavenCandidateId`）与远程发布互斥：两者同传属于配置错误，
     * 调用方应据此 fail-fast，而不是静默让位——避免 CI 环境变量残留导致发布落空。
     */
    fun isEnabled(properties: (String) -> String?): Boolean =
        properties(ENABLE_PROPERTY) == "true"

    /** 候选模式是否激活（与远程发布互斥的另一条接线）。 */
    fun isCandidateActive(properties: (String) -> String?): Boolean =
        properties("loomMavenCandidateId") != null

    /**
     * 计算模块/根项目的生效版本。
     *
     * 版本覆盖 `-PloomRemoteVersion` 是远程发布的专用开关，**只在远程发布确已启用时才生效**；
     * 普通构建与候选构建一律忽略它，保证候选门禁核验的 VERSION 文件字节与产物坐标永不分叉。
     * 候选与远程同传时抛 [GradleException]，由配置期 fail-fast。
     */
    fun effectiveVersion(baseVersion: String, properties: (String) -> String?): String {
        if (isCandidateActive(properties) && isEnabled(properties)) {
            throw GradleException(
                "远程 Maven 发布（-$ENABLE_PROPERTY=true）不得与 Maven 候选（-PloomMavenCandidateId）同时启用；" +
                    "候选验证只写本地 file 仓，二者互斥，请分成两次独立构建。",
            )
        }
        if (!isEnabled(properties)) return baseVersion
        return properties(VERSION_PROPERTY)?.takeIf { it.isNotBlank() } ?: baseVersion
    }

    /**
     * 依据是否 `-SNAPSHOT` 结尾路由仓地址。
     * 快照走 maven-snapshots，正式版与其余版本一律走 maven-releases；
     * 两者分别可用 [RELEASE_URL_PROPERTY] / [SNAPSHOT_URL_PROPERTY] 覆盖。
     */
    fun resolveRepository(version: String, releaseOverride: String?, snapshotOverride: String?): Pair<Boolean, URI> {
        val snapshot = version.endsWith("-SNAPSHOT")
        val raw = (if (snapshot) snapshotOverride else releaseOverride)
            ?: (if (snapshot) DEFAULT_SNAPSHOT_URL else DEFAULT_RELEASE_URL)
        return snapshot to checkedUri(raw)
    }

    /** 校验远程仓地址，拒绝非 http/https、内嵌凭据、查询串和片段。 */
    fun checkedUri(raw: String): URI {
        val uri = try {
            URI(raw)
        } catch (failure: Exception) {
            throw GradleException("远程 Maven 仓地址不是合法 URI：$raw", failure)
        }
        if (uri.scheme != "http" && uri.scheme != "https") {
            throw GradleException("远程 Maven 仓只允许 http/https 地址：$raw")
        }
        if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
            throw GradleException("远程 Maven 仓不接受用户身份信息、查询串或片段：$raw")
        }
        return uri
    }

    /**
     * 汇总一次远程发布所需全部输入；任一环节不满足即在配置期抛出可读诊断。
     * [properties] 用属性名取值，调用方通常是 `Project.providers.gradleProperty`。
     */
    fun resolveRequest(
        baseVersion: String,
        properties: (String) -> String?,
    ): Request {
        val version = properties(VERSION_PROPERTY)?.takeIf { it.isNotBlank() } ?: baseVersion
        if (version.isBlank() || version.any { it.isWhitespace() }) {
            throw GradleException("远程 Maven 发布不接受空版本号或含空白的版本号：$version")
        }
        val username = properties(USERNAME_PROPERTY).orEmpty()
        val password = properties(PASSWORD_PROPERTY).orEmpty()
        if (username.isBlank() || password.isBlank()) {
            throw GradleException(
                "远程 Maven 发布缺少凭据：请提供 -P$USERNAME_PROPERTY 与 -P$PASSWORD_PROPERTY（CI 可经 ORG_GRADLE_PROJECT_ 环境变量注入）。",
            )
        }
        val (snapshot, url) = resolveRepository(version, properties(RELEASE_URL_PROPERTY), properties(SNAPSHOT_URL_PROPERTY))
        return Request(version, snapshot, url, username, password)
    }
}
