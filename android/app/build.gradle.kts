import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // P4 Compose UI（native-migration §3）：编译器插件随 Kotlin 2.4.0 同版本
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.zzh.goodhub"
    // P5｜4 构建链 Gradle-only：flutter.* 版本引用改显式值（摘除 flutter-gradle-plugin）。
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    buildFeatures {
        // 端侧引擎控制面 AIDL（on-device S1-2）：IOnDeviceEngineService
        aidl = true
        // P4 Compose UI 平移（native-migration §3）
        compose = true
        // BuildConfig.DEBUG（kDebugBuild 闸：debug 联调入口自闸）
        buildConfig = true
    }

    // 云路默认配置已移除（用户拍板 2026-12-17：默认配置退役）——云端模型一律走
    // 设置页 BYOK profile（用户自建自管），无内嵌默认 key。env map 仅余 UPDATE_SOURCE_URL。
    defaultConfig {
        val envFile = rootProject.file("../.env")
        val env = mutableMapOf<String, String>()
        if (envFile.exists()) {
            envFile.readLines().forEach { line ->
                val idx = line.indexOf('=')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim().trim('"')
                    env[key] = value
                }
            }
        }
        // dogfood 渠道功能闸（2026-11-20 渠道拍板的运行时出口）：defaultConfig
        // false，dogfood buildType 覆写 true——实验特性白名单挂位（DebugFacts 暴露）。
        buildConfigField("boolean", "DOGFOOD", "false")
        // 应用内自更新源缺省（dart-define UPDATE_SOURCE_URL 的 Gradle 等价，release-r2
        // 发布链）：优先构建环境变量（release-r2 导出 SRC_URL）→ 回退 .env 键。
        buildConfigField(
            "String",
            "UPDATE_SOURCE_URL",
            "\"${System.getenv("UPDATE_SOURCE_URL") ?: env["UPDATE_SOURCE_URL"] ?: ""}\"",
        )
        // 版本三件单源 = android/version.properties（Gradle-only，2026-11-21）：
        // 消费方 bump-version.sh（读写）/ release-r2.sh（读）；文件缺失回退显式值兜底。
        // Flutter 时代 pubspec build 号 + 2000 拆分偏移随 splits 退役——本值即真实 versionCode。
        val versionProps = Properties().apply {
            val vf = rootProject.file("version.properties")
            if (vf.exists()) vf.inputStream().use { load(it) }
        }
        versionCode = (versionProps.getProperty("versionCode") ?: "4020").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1.0.0-p5"
    }

    // release 签名（2026-12-25 方案 A：与 goodTools 插件同 keystore 对齐同签名私有
    // 生态）：凭据走 ../.env 的 RELEASE_* 键（与 goodTools 仓同一份 jks，gitignore 内）。
    // 缺凭据回退 debug 签名（本地开发不炸，但与 goodTools 不同签名 → 插件信任卡不认）。
    signingConfigs {
        create("release") {
            val envFile = rootProject.file("../.env")
            val env = mutableMapOf<String, String>()
            if (envFile.exists()) {
                envFile.readLines().forEach { line ->
                    val idx = line.indexOf('=')
                    if (idx > 0) env[line.substring(0, idx).trim()] = line.substring(idx + 1).trim().trim('"')
                }
            }
            storeFile = env["RELEASE_STORE_FILE"]?.let { file(it) }
            storePassword = env["RELEASE_STORE_PASSWORD"]
            keyAlias = env["RELEASE_KEY_ALIAS"]
            keyPassword = env["RELEASE_KEY_PASSWORD"]
        }
    }

    // S3 换线（2026-10-29）：cpp/ 探针三件（engine_probe/genie_smoke/
    // genie_session）随裸 Genie C API 链整体退役——推理后端 = geniex-android
    // AAR（Maven，自带 QNN 2.45 运行时全家桶）。
    // S3-6（2026-10-29）：数据面消费 worker 回归——engine_data_worker.cpp 仅做
    // RingBuffer 消费 + Dart 端口投递（§6.4 管道件），推理闭环仍在 :engine。
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            // QNN HTP DSP Skel（libQnnHtpV79Skel.so）必须以真实文件存在于
            // /data/app/.../lib/ 供 QNN 运行时读取（无法从 APK 内 mmap 直读），
            // 故强制解压打包（extractNativeLibs=true）——否则 dlopen 绝对路径
            // 全空、探针四项全 FAIL（2026-10-28 真机实证）。
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // 纯 JVM 单测：android.util.Log 等框架桩返回默认值（不抛 not mocked）——
        // NpuCircuitBreaker 等被测类含 Log 留痕调用（2026-11-02 盲区批）。
        unitTests.isReturnDefaultValues = true
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        // 测量变体隔离（2026-11-04）：GOODHUB_BENCH_ID 在场时 applicationId 加
        // 后缀（com.zzh.goodhub.bench）——bench 构建与日常 App 并存安装，
        // 防止 ON_DEVICE_BENCH 启动测量轮抢占日常 App 的引擎（真机回归实证：
        // bench 侧载日常包后启动即自动跑测量 + 失败装载无限重试，正常聊天被挤）。
        // 默认（无环境变量）= 正常 applicationId，构建口径零变化。
        applicationId = "com.zzh.goodhub" +
            (System.getenv("GOODHUB_BENCH_ID")?.takeIf { it.isNotBlank() }
                ?.let { ".$it" } ?: "")
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        // 兼容拍板沿用 goodshare：Android 14+，不做低版本兼容
        minSdk = 34
        targetSdk = 36
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // dogfood 渠道（2026-11-20 用户拍板）：release 基础 + versionName -dogfood
        // 后缀，同包名覆盖安装，不设 productFlavor；签名沿用 release（goodtools-release.jks，2026-12-25 方案 A）。
        create("dogfood") {
            initWith(getByName("release"))
            versionNameSuffix = "-dogfood"
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "DOGFOOD", "true")
        }
    }

    packaging {
        // npu-geniex-runtime 拆分（设计稿 §4，2026-11-01）：geniex-android
        // 0.10.0 全家桶 native 库全部移出 APK（classes-only），运行时按机型
        // 下载 AAR 后经 GenieXRuntime 解压装载（app storage + ADSP_LIBRARY_PATH
        // 通道，Spike-1 实证）。excludes 按库族通配（AAR 51 库全覆盖），
        // 不得使用宽泛 lib*.so（防误伤自有 libgdw/libengine_tombstone 与
        // 内置基线 liblitertlm_jni）。
        // 例外：libgeniex_plugin_{llama_cpp,qairt}.so（合计 614KB）留守 APK——
        // GenieXSdk.init() 从 nativeLibraryDir 注册插件，缺失即回调 onFailure
        // （P1 验收 12:27 实证）；其 NEEDED 核心库由 GenieXRuntime 预载解决。
        jniLibs.excludes += setOf(
            "**/libgeniex.so",
            "**/libgeniex-proc.so",
            "**/libgeniex-proc-vision.so",
            "**/libgeniex_core.so",
            "**/libgeniex_vlm.so",
            "**/libggml*.so",
            "**/libllama*.so",
            "**/libmtmd.so",
            "**/libnpu_jni.so",
            "**/libQnn*.so",
            "**/libhta_hexagon*.so",
            "**/libomp.so",
            "**/libPlatformValidatorShared.so",
            "**/libcalculator.so",
            "**/libCalculator_skel.so",
        )
    }
}

dependencies {
    // P5｜4 构建链 Gradle-only：androidx.activity 原由 flutter-gradle-plugin
    // 传递引入，摘除后显式声明（ComposeView 宿主 ComponentActivity 面）。
    implementation("androidx.activity:activity:1.9.3")

    // :engine 数据面 TokenRingBuffer JVM 单测（on-device S1-3）。
    testImplementation("junit:junit:4.13.2")

    // Bundle 缝回归钉（2026-10-31 用户裁决）：android.os.Bundle 在纯 JUnit 不可
    // 实例化，SessionTicketWire/GenerationParams 往返单测需 Robolectric 模拟。
    testImplementation("org.robolectric:robolectric:4.14.1")

    // 端侧 LLM 运行时（M2 自 goodshare 随迁）：LiteRT-LM 纯 Kotlin 引擎（Maven Central，
    // 无 NDK/CMake），跑 .litertlm 模型包。坐标经 AndroLLM 实际工程核实（2026-09-29）：
    // artifact 为 litertlm-android，非 litert-lm（后者在 Maven Central 不存在，构建期即解析失败）。
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.1")

    // :engine 端侧推理后端（S3 换线，2026-10-29）：官方 GenieX Android 绑定
    // （官方 GenieX Chat 同款管线）。4B 同资产同参数对照钉死裸 libGenie C API
    // 存在 2.5× 运行时代差（详见 on-device epic devlog），此为达标唯一路径。
    // AAR 自带 QNN 2.45 全家桶（jni/）——jniLibs 的同名 2.51 库已移除让位；
    // libQnnHtpPrepare.so（87MB，离线编译用）经 packaging excludes 排除。
    // 0.3.5 → 0.10.0（2026-10-31 升级评估）：对齐官方当前版，复查三手写补丁
    // （stopWords qairt 通道 / enableThinking / Token 乱码回调面）在新版的存废。
    implementation("com.qualcomm.qti:geniex-android:0.10.0")

    // geniex-android 绑定 API 面为 Kotlin 协程（Flow/runBlocking）；AAR pom
    // 未带传递依赖，显式钉住（官方 App 同样显式引 kotlinx-serialization 族）。
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 插件接入契约（AIDL + 发现约定常量）的唯一物理副本在独立仓 goodhub-mcp-sdk
    // 的 :contract 模块。宿主此前自带的 AIDL 副本已删除（2026-10-20）——
    // 改由本坐标提供，保证宿主与插件侧字节级同一份契约。
    // 解析路径：复合构建（android/settings.gradle.kts 的 includeBuild，优先）
    // → mavenLocal()（toolbox run sdk-dep 发布）→ 远端 Maven（坐标发布后）。
    // 版本与 contract_version 绑定，见 SDK 仓 VERSION 文件。
    implementation("com.zzh.goodhub.mcp:goodhub-mcp-contract:0.6.1")

    // P2 合流（native-migration §4.2）：:app mcp 桥包消费 :core 语义内核
    implementation(project(":core"))

    // JSON 面（插件接线批）：本地插件信任/开关持久化桥（:core 的 gson 为
    // implementation 不传递；:app 自持同版本）。JVM 单测禁 org.json
    // （android.jar 桩 returnDefaultValues 下 put 返 null 即 NPE）。
    implementation("com.google.code.gson:gson:2.11.0")

    // P4 Compose UI（native-migration §3）：BOM 对齐 + 设计 token 随迁件
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // 图标全集（Icons.Outlined/Public 等在 core 集缺席；BOM 对齐）
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation(project(":core:tokens"))

    // 真机 AI 调试桥（native-migration P4 基线采集）：仅 debug 装配（AAR 复合构建）
    // 0.5.2 → 0.5.5：勾选态投影（0.5.3）+ wait_ui/backDispatcher/锚点硬过滤（0.5.4）
    // + Json Collection 序列化修复（0.5.5）；compose 扩展 0.4.9 → 0.5.0 同批升级。
    debugImplementation("com.appdebugbridge:app-debug-bridge:0.5.5")
    // 统一节点源（compose 投影）：ComposeSemanticsCollector 产 DebugNode 喂观测+动作双面
    debugImplementation("com.appdebugbridge:app-debug-bridge-compose:0.5.0")

    // 0.5.5 契约钉 JVM 单测：src/test 同时编 debug/release 变体，须显式声明 testImplementation
    // （debugImplementation 不进 release 单测编译类路径）。
    testImplementation("com.appdebugbridge:app-debug-bridge:0.5.5")
    testImplementation("com.appdebugbridge:app-debug-bridge-compose:0.5.0")
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

// P5｜4 构建链 Gradle-only：flutter{} 源指向块随 flutter-gradle-plugin 一并摘除。
