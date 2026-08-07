## 1. 建立流程 seam 与生产 adapter

- [x] 1.1 在 `com.slizm.trans.translation` 下定义最小的选区读取、翻译引擎、结果视图、桌宠状态和历史记录 seam，并确认每个 seam 都有生产实现与测试 fake 的用途。
- [x] 1.2 为 `UiaSelectionSidecarClient`、`TranslationService`、`Panel`、`PetStatusClient` 和 `TranslationHistoryStore` 创建生产 adapter，保持现有协议、错误文本和异步历史写入行为。
- [x] 1.3 为选区读取、翻译引擎、结果视图和桌宠状态创建记录型或可控的测试 fake，支持延迟、增量、重启、失败和取消场景。

## 2. 实现 TranslationFlow

- [x] 2.1 将当前翻译请求 token、当前 future、取消逻辑、语言上下文和成功历史记录整理为 `TranslationFlow` 的内部请求实现，并通过结果视图、状态和历史 seam 交付副作用。
- [x] 2.2 将选区来源窗口捕获、单飞 executor、重复触发抑制和选区失败映射迁移到 `TranslationFlow`，区分读取锁与翻译请求 token。
- [x] 2.3 支持从来源窗口句柄、当前选区和直接文本三种入口进入同一流程；确保旧请求的增量、重启、完成和失败回调不能更新当前请求。
- [x] 2.4 增加 closed 状态和确定性的关闭顺序：先拒绝新任务，再取消当前翻译，最后停止选区执行器并释放流程资源。

## 3. 接回应用入口与运行时配置

- [x] 3.1 修改 `AppModel` 的生产装配，持有 `TranslationFlow`，删除选区 executor、`selectionInFlight`、选区错误呈现和重复 JavaFX 线程切换逻辑。
- [x] 3.2 保留 `AppModel` 的设置保存、API 配置组切换、翻译引擎替换和语言更新职责，并将运行时更新转交给 `TranslationFlow`。
- [x] 3.3 修改全局热键回调和 `Tray` 菜单入口，使两者只通过 `AppModel` 的窄入口进入统一流程，并保留托盘打开菜单前捕获来源窗口的行为。
- [x] 3.4 调整 `App.stop()` 和退出路径的关闭顺序，确保 `TranslationFlow`、热键、历史记录、面板和托盘资源都能完成清理。

## 4. 增加流程级测试并保留 adapter 测试

- [x] 4.1 新增 `TranslationFlowTest`，覆盖热键/托盘等价入口、来源窗口句柄、无句柄回退、选区单飞和读取结束后再次触发。
- [x] 4.2 在 `TranslationFlowTest` 中覆盖新请求取消旧请求、旧增量/重启/完成回调过滤、翻译成功历史记录、翻译失败和选区失败。
- [x] 4.3 在 `TranslationFlowTest` 中覆盖后台回调的视图事件顺序、关闭后拒绝新任务、执行器停止和状态 adapter 调用。
- [x] 4.4 更新 `AppModelApiProfileTest`、托盘测试和已有翻译测试的装配方式；保留 `PanelBehaviorTest` 对 JavaFX 面板 adapter 的行为覆盖，不再用它验证流程并发规则。

## 5. 验证与平台回归

- [x] 5.1 运行 `mvn test`，确认现有测试与新增流程测试全部通过，并检查没有遗留对 `Panel` 私有静态字段的流程级依赖。
- [ ] 5.2 在 Windows 上验证全局热键和托盘翻译都读取正确来源窗口，重复触发只产生一次读取任务，旧翻译不会污染新面板。
- [ ] 5.3 在 Windows 上验证设置保存、快捷语言重译、面板关闭和应用退出没有改变现有 OpenSpec 行为；记录失败时的降级或回滚结果。
