package com.zzh.goodhub

/**
 * debug 变体应用类（debug-bridge 全端口适配批）：覆写装配钩子注入全端口调试桥。
 * debug manifest 以 tools:replace="android:name" 切换 application——
 * release 构建不合并本覆盖（主源集 GoodhubApplication 空实现零引用不打包）。
 */
class GoodhubApplicationDebug : GoodhubApplication() {

    override fun installDebugBridge() {
        com.zzh.goodhub.debug.DebugBridgeWiring.install(this)
    }
}
