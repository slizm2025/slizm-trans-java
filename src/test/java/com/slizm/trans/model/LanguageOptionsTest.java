package com.slizm.trans.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanguageOptionsTest {

    @Test
    void targetsExcludeAutoDetect() {
        assertFalse(LanguageOptions.targets().contains(LanguageOptions.AUTO));
        assertEquals(LanguageOptions.AUTO, LanguageOptions.sources().get(0));
    }

    @Test
    void resolveIgnoresCase() {
        assertEquals("zh-Hans", LanguageOptions.resolve("ZH-HANS", LanguageOptions.targets()).code());
        assertEquals("auto", LanguageOptions.resolve("Auto", LanguageOptions.sources()).code());
    }

    /** 默认配置里的代码必须都能在候选中命中，否则打开设置就会多出一个"自定义"项。 */
    @Test
    void defaultSettingsCodesAreInCatalog() {
        TranslationSettings defaults = TranslationSettings.defaults();
        assertTrue(LanguageOptions.targets().stream()
                .anyMatch(option -> option.code().equalsIgnoreCase(defaults.getTargetLanguage())));
        assertTrue(LanguageOptions.sources().stream()
                .anyMatch(option -> option.code().equalsIgnoreCase(defaults.getSourceLanguage())));
    }

    /** 老配置里手写的代码要原样保留，不能被悄悄换成默认语言。 */
    @Test
    void unknownCodeIsKeptAsCustomEntry() {
        LanguageOption resolved = LanguageOptions.resolve("pt-BR", LanguageOptions.targets());
        assertEquals("pt-BR", resolved.code());
        assertEquals("自定义", resolved.label());
    }

    @Test
    void blankCodeFallsBackToFirstOption() {
        assertEquals(LanguageOptions.targets().get(0), LanguageOptions.resolve("  ", LanguageOptions.targets()));
    }
}
