## Purpose

为翻译悬浮面板提供可预测、由用户控制的关闭和移动体验，使用户能够在阅读或操作译文时保持面板可见，并在需要时快速关闭或重新定位。

## ADDED Requirements

### Requirement: Popup remains visible until an explicit dismissal
翻译悬浮面板 MUST NOT 因固定时长、译文长度、流式翻译兜底时限、鼠标移入/移出或内容更新而自动隐藏。面板 MUST 提供关闭按钮和 Esc 键手动关闭入口；点击面板窗口外的屏幕区域时 MUST 自动关闭。该外部点击判断 MUST 不依赖面板此前是否获得过焦点或被点击过；面板由快捷键唤起后，第一次发生在面板展示区域外的主键点击也 MUST 立即关闭面板。点击面板卡片及其子控件区域 MUST NOT 触发外部点击关闭。

#### Scenario: Completed translation stays visible
- **WHEN** 翻译结果展示完成且用户没有执行关闭操作
- **THEN** 面板持续显示，不论经过的时间或鼠标是否移出面板

#### Scenario: Streaming fallback does not dismiss popup
- **WHEN** 流式翻译开始、持续接收或完成，且用户没有关闭面板
- **THEN** 面板持续显示，流式状态变化不会启动或触发自动隐藏

#### Scenario: Close button dismisses popup
- **WHEN** 用户点击面板中的关闭按钮
- **THEN** 面板立即隐藏并停止当前展示/流式播放，不再显示当前结果

#### Scenario: Escape dismisses popup
- **WHEN** 面板处于显示状态且用户按下 Esc
- **THEN** 面板立即隐藏

#### Scenario: Click outside dismisses popup
- **WHEN** 面板处于显示状态且用户点击面板卡片边界之外的屏幕区域
- **THEN** 面板立即隐藏

#### Scenario: First outside click after shortcut activation dismisses popup
- **WHEN** 面板由快捷键首次唤起，用户没有先点击面板内部
- **AND** 用户第一次点击面板展示区域外的屏幕区域
- **THEN** 面板立即隐藏

#### Scenario: Click inside does not dismiss popup
- **WHEN** 用户点击面板卡片、滚动区域、语言选择器、复制按钮或固定区域
- **THEN** 面板保持显示，并执行被点击控件自身的操作

### Requirement: Popup can be moved by dragging
翻译悬浮面板 MUST 支持用户在面板卡片的可拖动区域按住鼠标左键移动；拖动过程中窗口位置 MUST 跟随指针移动并保持按下位置与窗口原位置之间的偏移。拖动操作 MUST NOT 修改翻译内容或触发面板关闭。

#### Scenario: Drag popup to a new position
- **WHEN** 用户在面板卡片的非交互拖动区域按下左键并移动指针
- **THEN** 面板跟随指针移动到新位置，且保持窗口完整位于当前屏幕可视区域内（如有边界约束）

#### Scenario: Release ends dragging
- **WHEN** 用户释放用于拖动的左键
- **THEN** 面板停止跟随指针，并保持在释放时的位置

#### Scenario: Interactive controls remain usable
- **WHEN** 用户在关闭、复制、语言选择或滚动等交互控件上点击或拖动
- **THEN** 控件正常响应，控件操作不会被误判为移动面板
