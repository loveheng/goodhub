package com.zzh.goodhub.ui.pages

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zzh.goodhub.ui.sections.TaskLedgerSection
import com.zzh.goodhub.ui.sections.TaskLedgerUiSource

/**
 * 任务对账页（对位 lib/ui/task_ledger_page.dart）。
 *
 * 入口 = 会话侧边栏底部横排工具带（高频可达：用户在 goodshare 点完 AI 任务
 * 后，拉侧边栏即可确认「被处理了没有」）。内容复用 [TaskLedgerSection]
 * （与设置页段同一组件，账本经注入位传入——视图不持领域单例）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskLedgerPage(ledger: TaskLedgerUiSource?) {
    // insets 清零理由同 SettingsPage（壳级已消费，防双份留白）。
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { inner ->
        Column(Modifier.padding(inner)) {
            TaskLedgerSection(ledger = ledger)
        }
    }
}
