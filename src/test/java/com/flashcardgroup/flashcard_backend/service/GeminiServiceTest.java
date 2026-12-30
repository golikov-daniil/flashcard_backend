package com.flashcardgroup.flashcard_backend.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiServiceTest {
    @Test
    void requestsAndParsesEtymologyForBothPromptVariants() throws Exception {
        var service = new GeminiService("unused", "unused");
        for (List<String> targets : List.of(List.<String>of(), List.of("fr"))) {
            assertThat(GeminiService.buildLookupPrompt("bank", "en", targets))
                    .contains("\"Etymology\"", "empty string if uncertain");
        }
        assertThat(service.parseGeminiResponse("bank", "{\"Front\":\"edge\",\"Etymology\":\"Old Norse banki\"}").Etymology())
                .isEqualTo("Old Norse banki");
        assertThat(service.parseGeminiResponse("bank", "{\"Front\":\"edge\"}").Etymology()).isEmpty();
        assertThat(service.parseGeminiResponse("bank", "{\"Front\":\"edge\",\"Etymology\":null}").Etymology()).isEmpty();
    }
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

    @Test
    void contextGuidesMeaningWithAndWithoutTranslations() {
        for (List<String> targets : List.of(List.<String>of(), List.of("fr"))) {
            assertThat(GeminiService.buildLookupPrompt("bank", "en", targets, "She sat on the bank of the river."))
                    .contains("She sat on the bank of the river.", "Use CONTEXT to determine the intended meaning of WORD");
        }
    }

    @Test
    void blankOrMissingContextLeavesTheOriginalPromptUnchanged() {
        for (List<String> targets : List.of(List.<String>of(), List.of("fr"))) {
            String original = GeminiService.buildLookupPrompt("bank", "en", targets);
            assertThat(GeminiService.buildLookupPrompt("bank", "en", targets, "  ")).isEqualTo(original);
            assertThat(GeminiService.buildLookupPrompt("bank", "en", targets, null)).isEqualTo(original);
        }
    }
}
