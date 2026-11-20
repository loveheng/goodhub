pluginManagement {
    // P5｜4 构建链 Gradle-only（native-migration）：Flutter SDK 复合构建与
    // plugin-loader 已摘除——Dart 面归档 tag pre-p5-dart-archive 后退役。
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("com.android.application") version "9.1.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
    // Compose 编译器插件（Kotlin 2.x 起独立版本线，与 Kotlin 同版本）
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.0" apply false
}

include(":app")
include(":core")
// P4 设计 token 随迁（native-migration §3）：ConsoleTokens 随迁 Compose 落地面
include(":core:tokens")

// 真机 AI 调试桥（native-migration P4 基线采集接线）：纯 Kotlin AAR，仅 debug 装配。
// 2026-11-20 起消费活跃仓 app-debug-bridge（连字符仓，0.5.x 全家桶）。复合构建
// 不可用：活跃仓 AGP 8.5.0 与宿主 9.1.0 多版本同构建被禁——改走 mavenLocal
// 兜底路径（版本升级 = 桥仓 publishToMavenLocal 后改 app 内版本号）。
// includeBuild("/home/zzh/app/app-debug-bridge") {
//     dependencySubstitution {
//         substitute(module("com.appdebugbridge:library")).using(project(":library"))
//     }
// }

// ---------------------------------------------------------------------------
// 插件接入契约（AIDL）的唯一物理副本在独立仓 goodhub-mcp-sdk 的 :contract 模块。
// 用复合构建（composite build）直接消费其源码：宿主与插件侧共用同一份 AIDL 契约，
// 从根上消灭「跨仓手抄副本」这一漂移源（历史上 AIDL 曾有 3 份拷贝）。
//
// 仓路径：local.properties 的 mcpSdkRepo.path（相对**仓根**，默认 ../goodhub-mcp-sdk，
// 即 goodhub 的同级兄弟仓）；目录不存在时跳过复合构建，改由 mavenLocal() / 远端 Maven
// 坐标解析（此时须先跑 toolbox run sdk-dep 把 SDK 发布到本地 Maven）。
// ---------------------------------------------------------------------------
val mcpSdkRepoPath = run {
    val properties = java.util.Properties()
    val localProps = file("local.properties")
    if (localProps.exists()) localProps.inputStream().use { properties.load(it) }
    properties.getProperty("mcpSdkRepo.path") ?: "../goodhub-mcp-sdk"
}
// 基准 = 仓根（settings 目录 android/ 的上一级），不是 android/ 本身。
val mcpSdkRepoDir = java.io.File(rootDir.parentFile, mcpSdkRepoPath).canonicalFile
if (mcpSdkRepoDir.isDirectory) {
    includeBuild(mcpSdkRepoDir) {
        dependencySubstitution {
            substitute(module("com.zzh.goodhub.mcp:goodhub-mcp-contract"))
                .using(project(":contract"))
        }
    }
}
