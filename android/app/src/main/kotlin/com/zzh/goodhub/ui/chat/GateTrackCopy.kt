package com.zzh.goodhub.ui.chat

/**
 * 轨道占位卡与删除确认文案单源（对位 error_copy.kt 模式，ui-revamp 2026-11-21）：
 * 纯函数集中收敛 UI copy——单测直测映射，渲染位（DualTrackStream/ChatPage）只取用。
 *
 * 文案口径（ui-design §2）：内部术语禁直出——「L2 / 熔断 / 围栏 / 施工批号」等
 * 内部名词一律人话化；标题说清「发生了什么」，动作指向「弹出的裁决卡」。
 */

/** L2 写操作确认：轨道占位（裁决弹卡由编排桥承接，此处仅审计呈现）。 */
fun confirmPendingCopy(toolName: String): String = "⚠ 写操作待确认：$toolName"

/** 工具连续报错（熔断/步数墙）：轨道占位。 */
fun breakerPendingCopy(): String = "‼ 工具连续报错，本轮已暂停，请查看弹出的排查卡"

/** 敏感信息围栏拦截：轨道占位。 */
fun fencePendingCopy(): String = "‼ 检测到敏感信息，待确认后继续"

/** 任务计划待批准：轨道占位。 */
fun planConfirmPendingCopy(): String = "⚠ 任务计划待批准"

/** 会话删除确认卡正文（双闸之二：标题注入 + 不可逆警示）。 */
fun deleteSessionNotice(title: String): String =
    "「$title」将被永久删除，含全部消息记录，此操作不可撤销。"
