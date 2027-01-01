package com.flashcardgroup.discordbot;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface DiscordFlashcards {
    LinkResult link(String discordUserId, String code);

    boolean unlink(String discordUserId);

    Optional<String> beginLink(String discordUserId);

    Optional<Preview> lookup(String discordUserId, String word, String responseLanguage,
                             List<String> translationLanguages, String context) throws IOException;

    Optional<String> beginTranslationSelection(String discordUserId, String word, String responseLanguage, String context);

    Optional<Preview> lookupWithSelectedTranslations(String discordUserId, String previewId,
                                                     List<String> translationLanguages) throws IOException;

    Optional<Preview> preview(String discordUserId, String previewId);

    SaveResult save(String discordUserId, String previewId, int deckId);

    enum LinkResult { LINKED, ALREADY_LINKED, INVALID_CODE }

    enum SaveResult { SAVED, DUPLICATE, DECK_UNAVAILABLE, PREVIEW_UNAVAILABLE }

    record DeckChoice(int id, String name) {}

    record Preview(String id, String word, String definition, String example, String synonyms, String partOfSpeech,
                   Map<String, String> translations, String etymology, List<DeckChoice> decks) {}

    final class PreviewSupersededException extends IOException {}
}
