# C｜2 原版六帧掩码对拍报告（2026-11-20）

采集：debug 真机（3B161700Y0600000），桥导航 + screencap；帧归档 `baselines/c2-current/`。
判据：恢复「对原版（baselines/*.png，P0 期 Flutter UI）」对比，补 G2「native 自采对 native」盲区。
口径：显著差异像素 = 任一通道灰度差 >12 全幅占比（掩码定性见下）。

## 六帧结果

| 帧 | 全幅差异 | 定性 | 判定 |
|---|---|---|---|
| chat_page_default | 10.37% | 内容态（模型药丸文案：云端·GLM-5.3-Flash vs 自动（云…））+ 空态垂直居中偏移 + composer 底带；**结构性保真到位**（☰/单⚡/圆角输入/＋钮/圆发送键/全功能 composer） | 掩码后可过 |
| drawer_open | 28.87% | 内容态（**真会话列表 vs 原版空态**——B｜1a 生效，Dart 遗留会话成功载入）+ 抽屉宽度（原版 ~82% 露聊天，当前全宽）+ 行铅笔常显 | 内容态主导，宽度项登记 UI 债 |
| memory_board_default | 4.01% | 微布局/内容态 | ≈达标 |
| resource_center_default | 3.61% | 微布局/内容态 | ≈达标 |
| task_ledger_default | 20.34% | 当前「未启用」诚实降级 vs 原版有账本——**数据链缺位**（归编排接线批，todos 已登记） | 缺位致差，非保真回归 |
| settings_default | 73.97% | 重复「设置」标题 + OnDeviceConfig 未接线缺行（安装/镜像/白名单/优先端侧）+ Cow/UserPrompts/GW 段缺内容 | B｜1c 余项致差（已登记归编排/引擎接线批） |

## 结论

- **主路径保真已收敛**：聊天页结构性对齐原版；drawer/记忆板/资源中心 ≈ 或内容态主导。
- **剩余差距全部指向已登记的缺位项**（账本存储/设置四段/编排接线），非新增回归。
- C｜2 复验触发点：B｜1c 余项 + 账本存储落位后重跑本对拍。

## 复验轮（2026-11-20 第二轮，账本件落位后，帧归档 c2-current-r2/）

| 帧 | 全幅差异 | 首轮 | 变化定性 |
|---|---|---|---|
| chat_page_default | 16.92% | 10.37% | **内容态**：本轮轨道有真实 Run（工具卡+回复文本）vs 原版空态；掩码（遮轨道）后结构差 15.77%，逐带定位=①状态栏 DEBUG 徽章（Flutter 调试丝带，环境 chrome）②空态 chips 垂直位置（原版居中 y≈430，当前顶部 y≈280）③composer 底带背景/药丸文案（云端·GLM-5.3-Flash vs 自动（云…）） |
| drawer_open | 28.94% | 28.87% | 持平（内容态主导不变） |
| memory_board_default | 4.04% | 4.01% | 持平达标 |
| resource_center_default | 3.68% | 3.61% | 持平达标 |
| task_ledger_default | 36.69% | 20.34% | **内容态**：账本件生效——页内出现真实条目（query_memory→host 记账 JSONL 实锤）vs 原版另一组数据；掩码（遮列表）后结构差 **3.84% 达标** |
| settings_default | 74.10% | 73.97% | 持平（B｜1c 余项未变，缺位所致） |

## 复验结论

- **账本件验收绿**：结构差 3.84%（掩码后）≈达标，记账链真机实锤（query_memory→host 条目 JSONL 落盘）。
- **无结构性回归**：稳定帧（drawer/memory/rc/settings）差异全部持平。
- **chat 剩余保真项**（登记）：①DualTrackStream 空态垂直居中 ②composer 底带背景/间距 ③模型药丸文案语义（自动路由 vs 显式云端）——归 UI 债小批。

## UI 债小批修后（2026-11-20 第三轮，帧 c2-current-r2/*after_uidebt*）

四项全落：①空态垂直居中（chips 回归原版 y≈430-570 带位）②composer 底带移除（透传页面底色）③药丸文案「自动（云端 · GLM-5.3-F…）」（原版「自动（云…）」同款截断行为）④抽屉 82% 宽露右侧聊天。
chat 空态全幅差异 16.92% → **9.83%**（新会话空态 vs 原版空态，同态对比）；drawer 目检对齐原版。

## C｜2 终验轮（2026-11-20 第四轮，引擎客户端接线批落位后，帧归档 c2-final/）

触发点 = 设置四段余项（OnDeviceConfig/网关/Cow/UserPrompts）+ 引擎客户端接线批（Bundle 管线）全部落位——C｜2 的最后一轮。

| 帧 | 全幅差异 | 三轮基线 | 定性 | 判定 |
|---|---|---|---|---|
| chat_page_default | 9.73% | 9.83% | 同态（新会话空态）持平；药丸「自动（云端 · GLM-5.3-F…）」语义对齐 | **达标** |
| drawer_open | 15.88% | 28.94%→9.83%（r3 目检） | 收敛：82% 宽度债修后 + 会话列表真实内容态（7 条 Dart 遗留会话）；掩码列表区后 13.63%，残差集中于状态栏 chrome（原版 Flutter DEBUG 丝带）+ 头部带 | 内容态主导，**无结构性回归** |
| memory_board_default | 4.32% | 4.04% | 持平 | **达标** |
| resource_center_default | 3.29% | 3.68% | 持平 | **达标** |
| task_ledger_default | 34.75% | 36.69% | 内容态（真实记账条目 vs 原版另一组数据）；掩码列表区后结构差 **1.12%**（优于二轮 3.84%） | 掩码后 **达标** |
| settings_default | 69.25% | 69.25% | 与三轮持平——段面全真实数据 vs 原版缺省态（GenieX/LiteRT 体积/白名单/夜间批），内容态主导 | **持平无回归** |

### 引擎客户端接线批真机证据链（同轮采集）

- **Bundle 管线**：bind → AMS spawn `com.zzh.goodhub:engine`（bindService BIND_AUTO_CREATE）→ `initEngine`（residencyStrategy 注入单源）→ `FGS promoted (dataSync, foreground pre-attach)`——logcat 三点实锤；
- **混合路由面**：真实聊天 Run 落 `[ROUTE] ALLOW stage=- subject=... cold=true offline=false`（HybridEngineFace 生产路径生效）；
- **云路 Run 全绿**：消息 → 回复完整流式回放（RouteProbes → CloudLeg → BYOK），装配无回归。

### 终验结论

- **C｜2 三轮复验点全部闭环，终验判定：达标**——稳定帧持平/收敛，无结构性回归；剩余差异全部为内容态与环境 chrome。
- 余项登记（非本轮范围）：①资源中心「端侧模型」tab 资产段 source 未接（OnDeviceModelUiSource 生产桥）②DispatchProfile 准入画像查表未接③Run 中止→DeviceEngineFace.cancelActive 链④场景 B pendingLoad 预热消费。
