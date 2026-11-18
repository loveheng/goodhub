package goodhub.core.mcp

/**
 * MCP 层领域异常（语义源 lib/core/errors/mcp_error.dart，契约逐位镜像）。
 * 显式错误传递，禁裸抛。
 */
sealed class McpException(message: String) : Exception(message)

/** 网络层失败：连接拒绝、超时、非 2xx 状态码。 */
class McpNetworkException(message: String, val statusCode: Int? = null) : McpException(message)

/** 服务端返回的 JSON-RPC error 对象（code/message/data）。 */
class McpRpcException(val code: Int, message: String, val data: Any? = null) : McpException(message)

/**
 * 响应形状不符合契约（缺字段/类型不符）——契约违规立即暴露，禁猜测性兜底。
 *
 * W4 验收钉·协议版本容错：[taskId]/[itemId] 为 claim 载荷违约时尽力提取
 * 的回写锚（非空 = 消费循环可对该任务单次立即回写不兼容终态，禁重试防坏
 * 任务卡死循环；null = 无锚，兜底仍为超时回收）。
 */
class McpProtocolException(
    message: String,
    val taskId: String? = null,
    val itemId: String? = null,
) : McpException(message)

/** 步数墙超限（M1.5）。 */
class TurnWallExceeded(message: String) : McpException(message)

/**
 * 保留命名空间撞车（架构债 #15）：外部插件 / 手填端点声明宿主系统保留
 * serverId（如 `host` = 宿主虚拟服务）——装配期拒装，不静默挤占。
 */
class ReservedNamespaceException(message: String) : McpException(message)
