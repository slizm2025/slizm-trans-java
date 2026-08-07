## Context

参见 `proposal.md` 的 Why 和 Impact。当前 `AppModel` 在同一个类中混合设置提交、热键生命周期、选区读取、后台执行器和 JavaFX 线程切换；`TranslationController` 又直接依赖静态 `Panel`、静态 `PetStatusClient` 和历史记录。`Tray` 与全局热键已经是两个真实触发入口，UIA 侧车和桌面面板也分别是可替换的外部 adapter，因此这里存在真实的 seam，而不是为了测试凭空增加抽象。

现有 `improve-translation-popup-behavior` change 已定义面板的关闭、拖动和窗口身份契约；本设计不修改这些行为。现有 `named-api-profiles` change 已完成配置组能力；设置保存和运行时重建仍由 `AppModel` 管理，只改变翻译流程的调用关系。

## Goals / Non-Goals

**Goals:**

- 建立一个对外小、对内有足够实现深度的 `TranslationFlow` 模块，统一选区触发和直接文本重译。
- 将单飞读取、请求 token、取消、旧回调过滤和关闭状态集中在一个地方。
- 让完整流程可以通过 fake adapter 测试，而不必反射访问静态 `Panel` 字段。
- 让 JavaFX 线程切换和桌宠状态副作用停留在 adapter，不泄漏到核心流程。
- 保持已有翻译协议、历史 JSONL、面板行为、配置组和 UIA sidecar 协议不变。

**Non-Goals:**

- 不重写 `TranslationService` 的 HTTP、SSE、重试或提示词实现。
- 不重新设计悬浮面板的关闭、拖动、语言切换或任务栏行为。
- 不改变设置文件、API Key 存储、历史文件格式或 Windows sidecar stdout 协议。
- 不为只有一个生产实现且没有测试替代实现的内部细节建立公共 seam。
- 不引入新的第三方依赖或改变线程池的用户可见性能契约。

## Decisions

### 1. 以 `TranslationFlow` 作为唯一流程入口

新增 `TranslationFlow` 作为应用编排模块。它对外只暴露来源窗口捕获、从选区开始、从文本开始、运行时配置更新和关闭所需的少量操作；`AppModel` 不再直接提交选区读取任务，也不再直接把选区失败交给 `Panel`。

选择一个流程模块而不是继续扩展 `AppModel`，是因为 `AppModel` 已经有设置、凭据、热键和文件夹打开等独立职责。选择流程模块而不是把所有内容搬进 `Panel`，是因为翻译请求不应依赖 JavaFX 生命周期。

### 2. 保留内部请求实现，但把它放在流程模块的内部 seam

将当前 `TranslationController` 的请求 token、当前 future、语言上下文、历史记录和流式回调逻辑作为 `TranslationFlow` 的内部实现组成部分。可以保留一个包可见的请求协作者，以避免把选区读取和流式请求压缩成一个难以定位的超大文件；它不作为 `AppModel` 或桌面代码的公共入口。

这样既能集中“哪一个请求有权更新结果”的规则，又保留内部 seam 供请求生命周期测试使用。`AppModel` 仍可在设置保存或快捷语言切换后更新当前翻译引擎和语言上下文，但不再直接调用内部请求协作者。

### 3. 只在真实变化点建立 adapter

流程模块使用以下小型 seam，并为每个 seam 保留生产 adapter 与测试 fake：

- **选区读取 adapter**：封装来源窗口捕获、当前选区读取和指定窗口读取；生产实现适配 `UiaSelectionSidecarClient`。
- **翻译引擎 adapter**：暴露文本翻译和流式回调能力；生产实现适配现有 `TranslationService`，测试使用可控的 fake 以制造增量、重启、延迟和失败。
- **结果视图 adapter**：暴露开始流式、追加增量、重启流式、完成结果和显示消息；生产实现适配 `Panel` 并负责 JavaFX 线程切换，测试使用记录型 fake。
- **桌宠状态 adapter**：暴露 thinking、failed、result 三种状态更新；生产实现适配 `PetStatusClient`，测试使用记录型 fake。
- **历史记录 adapter**：复用现有 `TranslationHistoryStore` 的异步写入语义；流程模块只在当前请求成功时调用它，不把文件路径或 JSONL 细节带入流程逻辑。

这些 seam 都有至少两个适配角色（生产实现和测试 fake）。`TranslationFlow` 不直接依赖 JavaFX、JNA、`ProcessBuilder`、静态 `Panel` 或静态 `PetStatusClient`。

### 4. 单飞读取与请求 token 使用不同状态

选区读取单飞状态只保护“侧车读取任务不能重入”；请求 token 只保护“当前翻译有权交付结果”。读取完成后先释放单飞状态，再把文本提交到翻译请求；翻译请求被新文本取代时只推进 token 并取消 future，不复用读取锁。

这样可以保留当前行为：读取阶段避免启动多个侧车，翻译阶段允许新请求接管旧请求；两个并发规则不会互相阻塞。

### 5. 由 adapter 负责 UI 线程切换

`TranslationFlow` 只产生流程事件，不检查 JavaFX 线程。`Panel` 的结果视图 adapter 负责把开始流、增量、重启、完成和错误调度到 JavaFX 线程；非 JavaFX 测试可以同步记录事件。这个选择让流程测试不需要启动 JavaFX，也避免把 `Platform.runLater` 分散到多个调用点。

### 6. 由应用装配层管理生命周期和配置更新

`AppModel` 负责创建生产 adapter、持有 `TranslationHistoryStore`、在保存设置后更新翻译引擎/语言、注册热键以及在关闭时调用 `TranslationFlow.close()`。热键回调和托盘菜单动作只调用 `AppModel` 的窄入口；`AppModel` 再转交 `TranslationFlow`，因此两个入口不会各自维护流程规则。

### Alternatives considered

- **仅把 `AppModel` 的选区方法移动到一个 helper**：拒绝。它仍会让 `TranslationController` 直接触碰静态面板和桌宠状态，旧回调过滤的 seam 仍然泄漏。
- **把所有逻辑合并进 `Panel`**：拒绝。它会把后台请求、历史记录和 JavaFX 窗口生命周期耦合起来，降低模块 depth。
- **统一 `TranslationService` 与 `ConnectionTester` 的全部实现**：本 change 不做。两者虽然共享 URL、认证和状态码知识，但流式翻译与 `/models` 检查的协议形状不同；先完成流程 seam，再单独评估小范围传输知识复用。

## Risks / Trade-offs

- **[风险] 新增 seam 过多，形成浅模块。** → 每个 seam 必须同时有生产 adapter 和测试 fake；没有第二个适配角色的细节留在实现内部，并用删除测试验证抽象是否真正集中复杂度。
- **[风险] 异步迁移改变旧请求与新请求的竞态行为。** → 先为 token、取消、增量、重启和完成回调建立确定性 fake 测试；使用可控执行器，不用真实睡眠制造竞态。
- **[风险] 关闭时后台回调仍尝试更新面板。** → `TranslationFlow` 增加 closed 状态，关闭时先阻止新工作，再取消请求和停止执行器；adapter 对关闭后的事件不再交付。
- **[风险] 设置保存期间翻译引擎被替换。** → 保持 `AppModel` 的运行时更新顺序；引擎替换只影响后续请求，当前请求仍由 token 规则决定是否可交付。
- **[风险] 现有静态面板测试与新流程测试责任重叠。** → 保留面板行为测试验证 JavaFX adapter；新增流程测试只验证事件序列和副作用，不再读取 `Panel` 私有字段。

## Migration Plan

1. 为选区读取、翻译引擎、结果视图、桌宠状态和历史记录定义最小 seam，并建立生产 adapter；不改变现有入口行为。
2. 把 `TranslationController` 的请求生命周期改为通过结果视图、状态和历史 adapter 交付；为 token、取消、流式和失败场景补齐流程测试。
3. 实现 `TranslationFlow`，迁移 `AppModel` 的选区 executor、单飞状态、选区错误处理和直接文本重译入口。
4. 将热键、托盘和快捷语言切换全部接到 `TranslationFlow` 的窄入口，删除 `AppModel` 中重复的选区编排和 JavaFX 线程切换代码。
5. 在退出流程中先关闭 `TranslationFlow`，再注销热键、关闭历史记录；运行 `mvn test`，并在 Windows 上手动验证热键、托盘选区和关闭应用。
6. 回滚时只需恢复应用装配和调用关系；本 change 不写入新的持久化数据，也不需要数据迁移。
