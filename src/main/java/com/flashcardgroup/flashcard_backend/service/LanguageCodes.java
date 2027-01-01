package com.flashcardgroup.flashcard_backend.service;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/** Normalizes optional ISO language codes accepted by lookup routes. */
public final class LanguageCodes {
    private static final Set<String> ISO_LANGUAGES = Set.copyOf(Arrays.asList(Locale.getISOLanguages()));
    private LanguageCodes() {}

    public static String normalize(String language) {
        if (language == null) return null;
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        if ("ua".equals(normalized)) normalized = "uk";
        return ISO_LANGUAGES.contains(normalized) ? normalized : null;
    }
}
