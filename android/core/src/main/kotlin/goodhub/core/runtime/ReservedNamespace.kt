package goodhub.core.runtime

/**
 * 保留命名空间断言（Dart `reserved_namespace.dart` 语义镜像，P1 收尾批抽纯；
 * 架构债 #15 · 门禁 3）。
 *
 * 门禁语义：host 是宿主虚拟服务（HostTransport）的系统保留 serverId，**仅限
 * 内置 HostTransport**；外部插件（Binder）/ 手填 HTTP 端点声明 host 一律拒装
 * （抛 [ReservedNamespaceException]）。
 *
 * 命名仲裁未落地前重名走静默跳过，本断言是防挤占的唯一手段——故三路装配
 * （mount / mountEndpoint 委托 / 内部两段直挂循环）必须同点设防（只守一处会被绕过）。
 */

/** 宿主虚拟服务保留 serverId（Dart `kHostServerId` 同名同义，跨端键名唯一事实源）。 */
const val K_HOST_SERVER_ID = "host"

/** 接口探测面（S1c 能力化）：禁 is 具体类，按能力接口放行内置宿主传输。 */
interface ReservedNamespaceTransport

class ReservedNamespaceException(message: String) : RuntimeException(message)

/**
 * 断言 [serverId] 可被挂载：host 仅限内置 HostTransport（实现
 * [ReservedNamespaceTransport]），其余一律拒装。
 *
 * 抛 [ReservedNamespaceException] = 拒装（调用方按「宁缺勿炸」口径 DEGRADE
 * 跳过并通告，不得因一条误配端点炸掉整轮装配）。
 */
fun assertServerIdMountable(serverId: String, transport: Any) {
    if (serverId != K_HOST_SERVER_ID) return
    if (transport is ReservedNamespaceTransport) return
    throw ReservedNamespaceException(
        "serverId \"$K_HOST_SERVER_ID\" 为宿主保留命名空间，仅限内置 HostTransport 装配" +
            "（当前传输 ${transport::class.simpleName}）——外部插件 / 手填端点不得占用",
    )
}
