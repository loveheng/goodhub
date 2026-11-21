package goodhub.core.plugin

/**
 * 本地插件扫描映射纯面（语义源 pre-p5-dart-archive `BinderTransport.scanLocalPlugins`
 * + `local_plugin_discovery.dart`，契约逐位镜像；native-migration 插件接线批）。
 * 平台执行面（PackageManager queryIntentServices / 签名证书提取 / sha256Hex）留 :app 桥层。
 */

/** 平台扫描面提取的单条原始条目（纯数据，无平台类型）。 */
data class RawPluginEntry(
    val packageName: String,
    val serviceClassName: String,
    /** meta-data SERVER_ID；null/空 = 缺声明，跳过（不进目录，旧实现同口径）。 */
    val serverId: String?,
    /** meta-data SERVER_TITLE；null = 兜底 serverId。 */
    val serverTitle: String?,
    /** 首证书 SHA-256；null/空 = 指纹缺失（一律按第三方，§5 禁假阳红线）。 */
    val signatureSha256: String?,
)

/**
 * 扫描目录映射（保持输入顺序；口径与旧实现逐位镜像）：
 * - SERVER_ID 缺失（null/空）直接跳过——空 id 服务不进目录（gateway 同口径）；
 * - SERVER_TITLE 缺失兜底 serverId；
 * - 指纹缺失 → `signatureSha256` 空串且 `sameSignature=false`（按第三方，禁假阳）；
 * - sameSignature = 指纹非空 且 ∈ 宿主签名集（同签名私有生态零弹窗自动信任，§1.2.6）。
 */
fun buildLocalPluginInfos(
    entries: List<RawPluginEntry>,
    ownSignatures: Set<String>,
): List<LocalPluginInfo> = entries.mapNotNull { e ->
    val serverId = e.serverId?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val sha = e.signatureSha256.orEmpty()
    LocalPluginInfo(
        serverId = serverId,
        serverTitle = e.serverTitle ?: serverId,
        packageName = e.packageName,
        serviceClassName = e.serviceClassName,
        signatureSha256 = sha,
        sameSignature = sha.isNotEmpty() && ownSignatures.contains(sha),
    )
}
