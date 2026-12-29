package com.zzh.goodhub.ui.shell

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 壳导航总线（debug-bridge 全端口适配批）：把 [GoodhubShell] 的页面栈从局部
 * `remember` 提升为应用级单源——壳以 `collectAsState` 消费渲染，调试桥装配面
 * （debug 源集）以 [top] 观察当前节点、以 [push]/[pop]/[resetToHome] 驱动导航。
 *
 * 单 Activity 壳内页面为组合态，Activity 级路由（DebugRouteRegistry）只有
 * `home` 一个入口；壳内页面导航全部经本总线承载（能力图边动作 shell_navigate /
 * shell_back / shell_home 的执行端）。
 *
 * 栈状态随进程存活（Activity 重建不清栈）——与 `remember` 的差异是刻意选择：
 * 调试桥驱动与配置变更（旋转/主题切换重建）下页面栈保持连续。
 */
object ShellNavBus {

    private val mutableStack = MutableStateFlow<List<ShellPage>>(emptyList())

    /** 页面顶栏动作槽（双层顶栏挂账收口：子页面动作并壳顶栏 actions）。
     *  页面在组合期注册、DisposableEffect 卸载清理；壳顶栏 actions 渲染。
     *  RowScope 便于多按钮排布；null = 当前页无动作。 */
    var topActions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? by
        androidx.compose.runtime.mutableStateOf(null)
        private set

    /** 页面注册顶栏动作（组合期经 SideEffect 调用）。 */
    fun registerTopActions(actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)?) {
        topActions = actions
    }

    /** 页面栈（compose 侧 `collectAsState` 消费）。 */
    val stack: StateFlow<List<ShellPage>> = mutableStack

    /** 栈顶页面；null = 聊天主页。 */
    val top: ShellPage? get() = mutableStack.value.lastOrNull()

    /** 栈变更观察（调试桥装配挂接：revision bump + 日志留痕）。主线程同步回调。 */
    var onStackChange: ((List<ShellPage>) -> Unit)? = null

    /** 压入页面（抽屉入口 / 聊天页 utility 跳转 / 调试桥 shell_navigate 共用）。 */
    fun push(page: ShellPage) {
        mutableStack.value = mutableStack.value + page
        notifyChanged()
    }

    /** 弹出栈顶；已到主页返回 false（动作层据此回 popped=false 不冒充成功）。 */
    fun pop(): Boolean {
        val current = mutableStack.value
        if (current.isEmpty()) return false
        mutableStack.value = current.dropLast(1)
        notifyChanged()
        return true
    }

    /** 清栈回主页（resetHandler / shell_home 动作执行端）。 */
    fun resetToHome() {
        if (mutableStack.value.isEmpty()) return
        mutableStack.value = emptyList()
        notifyChanged()
    }

    private fun notifyChanged() {
        try {
            onStackChange?.invoke(mutableStack.value)
        } catch (e: Exception) {
            System.err.println("[DEGRADE] shell-nav listener: $e")
        }
    }
}
