package com.zzh.goodhub.mcpbridge

import goodhub.core.plugin.LocalPluginInfo
import goodhub.core.plugin.PluginTrustGate
import goodhub.core.plugin.localPluginTrustSatisfied

/**
 * 本地插件挂载准入单一入口（语义源 pre-p5-dart-archive
 * `local_plugin_switches.dart localPluginMountAllowed`，契约逐位镜像；
 * native-migration 插件接线批）。
 *
 * W1-S03 红线风格：信任判定经 `localPluginTrustSatisfied`，开关面在此合取——
 * 消费方（装配/网关两处闸门）禁再内联 sameSignature / isTrusted / enabled 组合。
 * 开关关闭 = 装配跳过（无提示卡，属用户主动摘除）。
 */
fun localPluginMountAllowed(
    info: LocalPluginInfo,
    gate: PluginTrustGate,
    switches: PluginSwitchStore,
): Boolean = localPluginTrustSatisfied(info, gate) && switches.isEnabled(info.packageName)
