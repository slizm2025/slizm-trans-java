## Purpose

明确翻译悬浮面板作为辅助窗口时的桌面窗口存在方式，避免其抢占 Windows 任务栏或制造注意力提示，同时保留设置窗口的常规应用窗口身份。

## ADDED Requirements

### Requirement: Popup is absent from the taskbar
翻译悬浮面板 MUST 从首次可见显示开始就以不创建独立任务栏按钮或普通应用窗口项的辅助窗口方式显示，不得先以普通窗口身份注册到任务栏后再通过后续样式修改隐藏，并 MUST NOT 请求 Windows 任务栏闪烁或其他注意力提示。面板仍可保持置顶以便展示，但其窗口身份不得改变设置窗口在任务栏中的可见性。

#### Scenario: Show translation popup without a taskbar item
- **WHEN** 应用显示翻译悬浮面板
- **THEN** Windows 任务栏从面板首次可见开始不新增翻译面板或 SlizmTrans 普通窗口图标或按钮，且设置窗口的任务栏状态保持不变

#### Scenario: Updating popup does not flash taskbar
- **WHEN** 面板显示新译文、流式追加内容、切换语言后重新渲染或被拖动
- **THEN** 面板不会新增任务栏项，也不会使任务栏图标闪烁或请求用户注意

#### Scenario: Shortcut activation does not expose popup taskbar item
- **WHEN** 用户通过快捷键首次显示翻译面板
- **THEN** Windows 任务栏不会出现翻译面板或 SlizmTrans 普通窗口图标或按钮

### Requirement: Settings window remains taskbar-visible
设置页面 MUST 继续使用正常的应用主窗口身份；当设置页面打开时，Windows 任务栏 MUST 展示设置窗口对应的图标/按钮。翻译面板的辅助窗口配置 MUST NOT 被应用到设置窗口。

#### Scenario: Open settings from tray
- **WHEN** 用户通过托盘菜单或托盘图标打开设置页面
- **THEN** 设置窗口显示并在任务栏保留正常的窗口项，且翻译面板不会额外创建任务栏项

#### Scenario: Hide settings while app keeps running
- **WHEN** 用户关闭设置页面但应用继续运行在托盘
- **THEN** 设置窗口隐藏其任务栏项，应用可继续通过托盘或快捷键工作，且不以翻译面板替代设置窗口的任务栏项
