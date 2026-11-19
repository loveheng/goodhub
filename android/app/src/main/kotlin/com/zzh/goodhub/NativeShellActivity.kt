package com.zzh.goodhub

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.zzh.goodhub.ui.chat.ChatRunBridge
import com.zzh.goodhub.chat.ChatRunExecutorFactory
import com.zzh.goodhub.mcpbridge.ByokCloudEngine
import com.zzh.goodhub.mcpbridge.ByokProtocol
import com.zzh.goodhub.mcpbridge.ByokStoreBridge
import com.zzh.goodhub.mcpbridge.SecureKeyValue
import com.zzh.goodhub.ui.chat.ChatPage
import com.zzh.goodhub.ui.chat.ChatUtilityPage
import com.zzh.goodhub.ui.chat.ChatPageUiSource
import com.zzh.goodhub.ui.chat.ChatStatusController
import com.zzh.goodhub.ui.chat.ConversationMetaUi
import com.zzh.goodhub.ui.shell.GoodhubShell
import com.zzh.goodhub.ui.theme.AppTheme
import com.zzh.goodhub.ui.theme.GoodhubTheme
import com.zzh.goodhub.ui.theme.readAppThemePref

/**
 * 装配壳宿主（native-migration 装配壳批次 + P5｜3 混合推理接线）：Compose 侧
 * 页面栈 + 抽屉四入口 + 聊天主路径装配。
 *
 * 与 MainActivity（Flutter 宿主）并行共存、不接管启动位（双轨切流归 P5｜6）；
 * 聊天页经 [ChatRunBridge] 接云路直连执行器（BYOK profile 在场即云路，缺席
 * 走页面内降级提示——禁静默）。
 * 主题 = AppTheme 偏好单源（与设置段族同键）。
 * 宿主形态 = ComposeView 直挂（无 activity-compose 依赖，compose-ui 自带 setContent）。
 */
class NativeShellActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = readAppThemePref(this)
        val chatSource = buildChatSource()
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                var appTheme by remember { mutableStateOf(saved ?: AppTheme.warm) }
                GoodhubTheme(appTheme) {
                    GoodhubShell(
                        chatSource = chatSource,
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

    /**
     * 聊天源生产装配（P5｜3 云路直连）：BYOK profile 在场 → ChatRunBridge 云路
     * 直连执行器；缺席 → null（页面降级提示，禁静默）。记忆/路由面（ChatRunDeps）
     * 随混合路由接线后并入——当前 null = plan 组装走静态前缀路径。
     */
    private fun buildChatSource(): ChatPageUiSource? {
        return try {
            val prefs = object : com.zzh.goodhub.mcpbridge.SharedPreferencesMirror {
                private val sp = getSharedPreferences("goodhub_byok", Context.MODE_PRIVATE)
                override fun getString(key: String): String? = sp.getString(key, null)
                override fun putString(key: String, value: String) {
                    sp.edit().putString(key, value).apply()
                }
                override fun remove(key: String) {
                    sp.edit().remove(key).apply()
                }
            }
            val secure = object : SecureKeyValue {
                // 验证档：明文 prefs 承载（AM1 HMAC 口径生产实现接 Keystore，随收口批换装）。
                private val sp = getSharedPreferences("goodhub_byok_secure", Context.MODE_PRIVATE)
                override fun read(key: String): String? = sp.getString(key, null)
                override fun write(key: String, value: String) {
                    sp.edit().putString(key, value).apply()
                }
                override fun delete(key: String) {
                    sp.edit().remove(key).apply()
                }
            }
            val byok = ByokStoreBridge(prefs, secure)
            val profiles = byok.load()
            val preferredId = byok.preferredProfileId() ?: profiles.firstOrNull()?.id
            val profile = profiles.firstOrNull { it.id == preferredId }
            val apiKey = profile?.let { byok.apiKey(it.id) }
            // 云端默认配置（用户拍板：云端用 .env 默认配置）——BYOK profile 缺席时
            // 回退 BuildConfig 注入面（构建期从仓根 .env 注入 TEST_LLM_* 三键）。
            val cloudProfile: ByokStoreBridge.ByokProfile? =
                profile?.let { p ->
                    ByokStoreBridge.ByokProfile(
                        id = p.id, name = p.name, protocol = p.protocol,
                        baseUrl = p.baseUrl, model = p.model,
                    )
                } ?: BuildConfig.CLOUD_BASE_URL.takeIf { it.isNotEmpty() }?.let { baseUrl ->
                    ByokStoreBridge.ByokProfile(
                        id = "env-default", name = "默认云端",
                        protocol = ByokProtocol.openaiCompatible,
                        baseUrl = baseUrl, model = BuildConfig.CLOUD_MODEL,
                    )
                }
            if (cloudProfile == null) {
                System.err.println("[DEGRADE] native-shell: BYOK profile 与 .env 默认配置均缺席，聊天走降级渲染态")
                return null
            }
            val key = apiKey ?: BuildConfig.CLOUD_API_KEY
            if (key.isEmpty()) {
                System.err.println("[DEGRADE] native-shell: 云路 API key 缺席，聊天走降级渲染态")
                return null
            }
            val executor = ChatRunExecutorFactory.cloudDirect { request ->
                ByokCloudEngine(cloudProfile, key).send(request).toList()
            }
            ChatRunBridge(executor = executor)
        } catch (e: Exception) {
            System.err.println("[DEGRADE] native-shell: 聊天源装配失败走降级: $e")
            null
        }
    }
}
