package com.slizm.trans.model;

import java.util.Locale;
import java.util.Objects;

public final class HotkeyConfiguration {
    private final int modifiers;
    private final int virtualKey;
    private final String display;

    public HotkeyConfiguration(int modifiers, int virtualKey, String display) {
        this.modifiers = modifiers;
        this.virtualKey = virtualKey;
        this.display = display;
    }

    public int getModifiers() {
        return modifiers;
    }

    public int getVirtualKey() {
        return virtualKey;
    }

    public boolean isDoubleAlt() {
        return modifiers == 0 && virtualKey == 0x12;
    }

    public String getDisplay() {
        return display;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof HotkeyConfiguration that)) {
            return false;
        }
        return modifiers == that.modifiers
                && virtualKey == that.virtualKey
                && Objects.equals(display, that.display);
    }

    @Override
    public int hashCode() {
        return Objects.hash(modifiers, virtualKey, display);
    }

    @Override
    public String toString() {
        return display;
    }

    public static HotkeyConfiguration parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("快捷键不能为空");
        }

        if ("ALT+ALT".equalsIgnoreCase(raw.replace(" ", ""))) {
            return new HotkeyConfiguration(0, 0x12, "ALT+ALT");
        }

        String normalized = raw.trim()
                .toUpperCase(Locale.ROOT)
                .replace(' ', '+')
                .replace("CTRL", "CONTROL")
                .replace("CMD", "META")
                .replace("WIN", "META")
                .replace("OPTION", "ALT")
                .replace("⌥", "ALT+")
                .replace("⌃", "CONTROL+")
                .replace("⇧", "SHIFT+")
                .replace("⌘", "META+");

        while (normalized.contains("++")) {
            normalized = normalized.replace("++", "+");
        }

        String[] parts = normalized.split("\\+");
        if (parts.length < 2) {
            throw new IllegalArgumentException("快捷键至少包含一个修饰键和一个主键: " + raw);
        }

        int modifiers = 0;
        Integer virtualKey = null;
        StringBuilder display = new StringBuilder();

        for (String part : parts) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            switch (token) {
                case "ALT" -> {
                    modifiers |= 0x0001; // MOD_ALT
                    append(display, "ALT");
                }
                case "CONTROL", "CTRL" -> {
                    modifiers |= 0x0002; // MOD_CONTROL
                    append(display, "CTRL");
                }
                case "SHIFT" -> {
                    modifiers |= 0x0004; // MOD_SHIFT
                    append(display, "SHIFT");
                }
                case "META", "WIN", "CMD" -> {
                    modifiers |= 0x0008; // MOD_WIN
                    append(display, "WIN");
                }
                default -> {
                    if (virtualKey != null) {
                        throw new IllegalArgumentException("快捷键只能包含一个主键: " + raw);
                    }
                    virtualKey = toVirtualKey(token);
                    append(display, token);
                }
            }
        }

        if (modifiers == 0 || virtualKey == null) {
            throw new IllegalArgumentException("快捷键至少包含一个修饰键和一个主键: " + raw);
        }

        return new HotkeyConfiguration(modifiers, virtualKey, display.toString());
    }

    private static void append(StringBuilder display, String token) {
        if (!display.isEmpty()) {
            display.append('+');
        }
        display.append(token);
    }

    private static int toVirtualKey(String token) {
        if (token.length() == 1) {
            char ch = token.charAt(0);
            if (ch >= 'A' && ch <= 'Z') {
                return ch;
            }
            if (ch >= '0' && ch <= '9') {
                return ch;
            }
        }
        if (token.startsWith("F") && token.length() <= 3) {
            try {
                int n = Integer.parseInt(token.substring(1));
                if (n >= 1 && n <= 24) {
                    return 0x70 + (n - 1);
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return switch (token) {
            case "SPACE" -> 0x20;
            case "TAB" -> 0x09;
            case "ENTER", "RETURN" -> 0x0D;
            case "ESC", "ESCAPE" -> 0x1B;
            case "UP" -> 0x26;
            case "DOWN" -> 0x28;
            case "LEFT" -> 0x25;
            case "RIGHT" -> 0x27;
            case "HOME" -> 0x24;
            case "END" -> 0x23;
            case "PAGEUP" -> 0x21;
            case "PAGEDOWN" -> 0x22;
            case "INSERT" -> 0x2D;
            case "DELETE" -> 0x2E;
            default -> throw new IllegalArgumentException("不支持的主键: " + token);
        };
    }
}
