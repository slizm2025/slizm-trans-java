# Verification Record

## Automated verification

Date: 2026-08-04

Command:

```text
mvn test
```

Result: **PASS**

- 67 tests executed.
- 0 failures.
- 0 errors.
- 0 skipped.
- `PanelBehaviorTest`: 8/8 passed, including the first outside-click regression case.
- `WindowsMouseClickObserverTest`: cleanup without prior registration passed.
- `WindowsPopupWindowTest`: defensive no-throw behavior passed.

The JavaFX panel fixture disables the native desktop observer only for deterministic JavaFX assertions. Production behavior keeps desktop observation enabled.

## Code-level verification

- The popup is shown as a transparent Stage owned before its first visible frame by a hidden `StageStyle.UTILITY` owner on Windows.
- The popup Stage does not set an application icon.
- The visible presentation path does not call `WindowsPopupWindow.applyNoTaskbar(...)` after `show()`.
- No taskbar flashing or attention-request API is used by the popup implementation.
- The settings page continues to use the primary Stage and its normal application-window identity.
- The native desktop click observer is started only while the popup is visible and is stopped by the unified hide/dispose path.

## Pending real Windows desktop acceptance

The following still require a real interactive Windows desktop run and are intentionally not marked complete in `tasks.md`:

1. Invoke translation from the shortcut while settings is hidden; confirm the first visible popup creates no temporary or persistent taskbar button.
2. Click outside once immediately after shortcut activation, without first clicking inside; confirm dismissal.
3. Update content, stream additional text, change languages, and drag the popup; confirm no taskbar icon or flashing appears.
4. Open and hide settings from the tray; confirm settings is the only normal taskbar window while visible.
5. Exercise tray menu, settings, popup, combo-box dropdowns, copy, scroll, Esc, and outside-click focus transitions together.

Until those checks are performed, automated tests establish the JavaFX/native lifecycle behavior but do not claim to prove Windows Shell taskbar rendering on every configuration.
