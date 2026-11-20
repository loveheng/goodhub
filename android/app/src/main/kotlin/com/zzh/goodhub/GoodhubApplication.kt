package com.zzh.goodhub

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * 应用宿主（debug-bridge 全端口适配批重构）：主源集零调试桥类型引用——
 * 调试桥（app-debug-bridge 0.5.x）是 debugImplementation，主源集直接引用会使
 * release 变体编译期即炸（隐性炸弹，重构前实测存在）。装配全量迁入 debug 源集
 * 子类 GoodhubApplicationDebug（debug manifest 覆盖 android:name）：
 * debug 构建在 loopback 起带鉴权 HTTP 服务（/debug/state、ui-tree、action、
 * screenshot、capabilities、plan、runs…），AI 客户端经 adb forward 结构化观测
 * 与按锚点操作；release 零引用不打包。
 *
 * 路由白名单 = 单 Activity 壳（GoodhubShell 内部页面栈为组合态，Activity 级
 * navigate 白名单只登记 `home`；壳内页面导航经 ShellNavBus 由壳导航动作承载）。
 */
open class GoodhubApplication : Application() {

    var currentActivity: Activity? = null
        private set

    /** 前台判定源（架构债 #29 补线）：最后 resumed 的 Activity（paused 即清）——
     * AppGateDelegate 据此分流确认卡双路（前台应用内卡 / 后台全屏醒目呼叫）。 */
    var resumedActivity: Activity? = null
        private set

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, s: Bundle?) { currentActivity = a }
            override fun onActivityStarted(a: Activity) { currentActivity = a }
            override fun onActivityResumed(a: Activity) { currentActivity = a; resumedActivity = a }
            override fun onActivityPaused(a: Activity) { if (resumedActivity === a) resumedActivity = null }
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // 桥只挂宿主主进程：:engine 子进程（Activity 缺席，currentActivity 恒 null）
        // 起桥会产生第二个发现实例，CLI 按最后发现行取端点会命中空壳桥。
        if (BuildConfig.DEBUG && myProcessName() == packageName) installDebugBridge()
    }

    private fun myProcessName(): String {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val pid = android.os.Process.myPid()
        return am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: packageName
    }

    /** 调试桥装配钩子（debug 源集子类覆写；release 主源集空实现零引用）。 */
    protected open fun installDebugBridge() {}
}
