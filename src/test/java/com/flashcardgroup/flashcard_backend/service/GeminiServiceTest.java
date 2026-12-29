package com.flashcardgroup.flashcard_backend.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiServiceTest {
    @Test
    void wordLanguageAsksForTheLanguageOfTheLookupWord() {
        assertThat(GeminiService.buildLookupPrompt("schlüpfte", "word_language", List.of()))
                .contains("RESPONSE_LANGUAGE: the language of WORD");
    }

    @Test
    void sameLanguageCanBeUsedForTheDefinitionAndATranslation() {
        assertThat(GeminiService.buildLookupPrompt("schlüpfte", "en", List.of("en", "fr")))
                .contains("RESPONSE_LANGUAGE: en", "TRANSLATION_TARGETS: en,fr",
                        "Front MUST be a meaning/definition (NOT a translation) written in RESPONSE_LANGUAGE",
                        "Translations are ONLY placed in the Translations object")
                .doesNotContain("Front MUST NOT be written in any language listed in TRANSLATION_TARGETS");
    }
}
