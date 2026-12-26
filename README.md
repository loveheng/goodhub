# goodhub

AI 宿主 App（master / 交互式 MCP 客户端）：认领并编排 goodshare 的远程 AI 任务（claim → 推理 → apply），同时对外经聚合网关把能力暴露给桌面 AI 平台。

**纯 Android 原生工程**（Kotlin + Compose，Gradle-only 构建链，无 Flutter 参与）。

## 功能面

- **MCP 双工总线**：多 Server 挂载（本地 Binder 插件 + 远程 Streamable HTTP）、前缀隔离路由、JIT 工具发现、`host__` 虚拟服务导出 + 四档策略投影。
- **混合推理**：云端 BYOK 多厂商（OpenAI 兼容 / Anthropic 双协议，SSE 流式，密钥 Keystore 加密存储）+ 端侧引擎（GenieX / NPU，`:engine` 独立进程）+ 云端自适应降级。
- **对外网关**：`:8766/mcp` Streamable HTTP 聚合服务（Bearer 配对 Token、投影隔离、环路防护、背压）。
- **权限与安全**：L1/L2 权限网关（确认卡 + 会话豁免）、PII 出站围栏、同机插件签名信任。
- **记忆沙盒**：memory/lessons/ops.log 三件套 + 看板页 + `$ref` 暂存池。
- **任务消费**：goodshare 任务认领循环（心跳/回写/熔断/对账账本）。

## 工程结构

```
android/
  app/    装配 + UI + mcpbridge（MCP 桥件）+ engine（:engine 进程面）+ chat（Run 编排）
  core/   纯 JVM 语义内核（mcp/tool/gate/loop/session/memory…，零 Android 依赖）
  core/tokens   ConsoleTokens 设计令牌
```

- 构建与测试命令唯一出处：`.agents/skills/goodhub-workflow/SKILL.md`
- 功能 → 代码/文档落点索引：`docs/project/index.md`
- 编码规范 SSOT：`docs/project/coding-standards.md`
- CI：`.github/workflows/ci.yml`（gradle 单测 + arch-guard-kotlin + Android Lint）

## 快速开始

```bash
cd android
./gradlew :app:assembleDebug          # 构建 debug 包
./gradlew :app:testDebugUnitTest :core:test   # 单测全量
```

最低 Android 14（minSdk 34，与 goodshare 口径对齐，不做低版本兼容）。
