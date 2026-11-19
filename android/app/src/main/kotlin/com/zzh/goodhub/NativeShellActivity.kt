package com.zzh.goodhub

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.zzh.goodhub.ui.shell.GoodhubShell
import com.zzh.goodhub.ui.theme.AppTheme
import com.zzh.goodhub.ui.theme.GoodhubTheme
import com.zzh.goodhub.ui.theme.readAppThemePref

/**
 * 装配壳宿主（native-migration 装配壳批次，P5 前夜）：Compose 侧页面栈 + 抽屉四入口。
 *
 * 与 MainActivity（Flutter 宿主）并行共存、不接管启动位——ChatPage 原生对位归 P5，
 * 聊天主路径不动；本 Activity 仅装配已平移的 Compose 页面（混态不对外发布口径）。
 * 主题 = AppTheme 偏好单源（与设置段族同键）。
 * 宿主形态 = ComposeView 直挂（无 activity-compose 依赖，compose-ui 自带 setContent）。
 */
class NativeShellActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = readAppThemePref(this)
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                var appTheme by remember { mutableStateOf(saved ?: AppTheme.warm) }
                GoodhubTheme(appTheme) {
                    GoodhubShell(
                        onFlash = { msg ->
                            // 跨页瞬态提示承载（验收缺口修补：原空实现吞降级提示）。
                            android.widget.Toast.makeText(
                                this@NativeShellActivity,
                                msg,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
            }
        }
        setContentView(composeView)
    }
}
