## Why

“选区 → 翻译 → 悬浮面板”是应用的主流程，但目前由 `AppModel`、`TranslationController`、UIA 侧车、全局热键、托盘和静态 `Panel` 共同编排。`AppModel` 同时承担设置/凭据提交、热键生命周期、选区并发控制、文件夹打开和 JavaFX 线程切换；请求取消、过时回调和历史记录又分散在 `TranslationController`，导致一次流程的规则跨越多个 seam，测试只能分别验证碎片。

现有功能已经明确了可保留的行为：选区读取单飞、翻译请求以新请求接管旧请求、旧流式回调不得污染新面板、失败必须呈现给用户。现在面板行为和 API 配置组的 OpenSpec 变更已完成，适合把这条主流程加深为一个有清晰 seam 的模块，而不再扩大 `AppModel` 的职责。

## What Changes

- 新增“选区翻译编排”模块，集中处理来源窗口句柄、选区读取、单飞控制、翻译请求接管、失败映射和结果交付。
- 让全局热键和托盘都进入同一条选区翻译流程；保留托盘抢焦点前捕获来源窗口的行为。
- 将 `AppModel` 中的选区 executor、`selectionInFlight`、选区错误呈现和翻译触发逻辑迁移到编排模块；`AppModel` 只保留应用生命周期、设置与运行时装配职责。
- 将 `TranslationController` 的请求生命周期与结果副作用整理为编排模块内部的实现；翻译、历史记录、面板更新和桌宠状态更新保持现有行为顺序。
- 通过可替换的 UI 与状态交付 adapter 测试完整流程，不再让流程测试依赖静态 `Panel` 状态。
- 保持现有外部行为：单飞选区读取、取消旧翻译、忽略旧请求残余流、记录成功历史、在 JavaFX 线程呈现错误和结果。
- 不改变翻译 HTTP 协议、API 配置组、历史文件格式、悬浮面板交互契约或 Windows UIA 侧车协议。

## Capabilities

### New Capabilities

- `selection-translation-orchestration`: 定义从来源窗口和选区读取到翻译结果交付的单一编排流程，以及并发、取消、过时结果和失败呈现规则。

### Modified Capabilities

无。现有 `openspec/specs/` 不包含可修改的主规格；面板行为与 API 配置组仍以各自已完成的 change 为准。

## Impact

- **应用编排**：重组 `AppModel` 与 `TranslationController`，新增一个承载选区翻译流程的模块。
- **平台 adapter**：继续使用 `UiaSelectionSidecarClient` 和 `GlobalHotkeyService`，但调用关系改为经过统一编排 seam。
- **桌面 adapter**：`Panel`、托盘和桌宠状态更新改为由结果交付 adapter 接收，不改变用户可见行为。
- **测试**：新增流程级测试，覆盖热键/托盘入口、来源窗口句柄、重复触发、旧请求取消、残余流过滤、选区失败、翻译失败、历史记录和退出清理。
- **依赖与协议**：不新增第三方依赖；不改变 UIA sidecar stdout 协议、翻译接口、历史 JSONL 格式或设置持久化格式。
