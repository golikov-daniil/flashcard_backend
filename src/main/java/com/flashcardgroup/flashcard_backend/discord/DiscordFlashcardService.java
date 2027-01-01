package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordFlashcards;
import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository.DraftReservation;
import com.flashcardgroup.flashcard_backend.service.DataService;
import com.flashcardgroup.flashcard_backend.service.FlashcardCreation;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
@ConditionalOnProperty(name = "discord.enabled", havingValue = "true")
class DiscordFlashcardService implements DiscordFlashcards {
    private final DiscordRepository discord;
    private final DataService data;
    private final GeminiService gemini;
    private final ObjectMapper json;

    DiscordFlashcardService(DiscordRepository discord, DataService data, GeminiService gemini, ObjectMapper json) {
        this.discord = discord;
        this.data = data;
        this.gemini = gemini;
        this.json = json;
    }

    @Override
    public LinkResult link(String discordUserId, String code) {
        if (!code.matches("[a-f0-9]{32}")) return LinkResult.INVALID_CODE;
        return switch (discord.claimCode(discordUserId, code)) {
            case LINKED -> LinkResult.LINKED;
            case ALREADY_LINKED -> LinkResult.ALREADY_LINKED;
            case INVALID_CODE -> LinkResult.INVALID_CODE;
        };
    }

    @Override
    public boolean unlink(String discordUserId) {
        return discord.unlink(discordUserId);
    }

    @Override
    public Optional<String> beginLink(String discordUserId) {
        return discord.beginLink(discordUserId);
    }

    @Override
    public Optional<Preview> lookup(String discordUserId, String word, String responseLanguage,
                                    List<String> translationLanguages, String context) throws IOException {
        var pending = discord.beginDraft(discordUserId);
        if (pending.isEmpty()) return Optional.empty();
        return Optional.of(completeLookup(discordUserId, pending.get(), word, responseLanguage, translationLanguages, context));
    }

    @Override
    public Optional<String> beginTranslationSelection(String discordUserId, String word, String responseLanguage, String context) {
        return discord.beginTranslationSelection(discordUserId, word, responseLanguage, context);
    }

    @Override
    public Optional<Preview> lookupWithSelectedTranslations(String discordUserId, String previewId,
                                                            List<String> translationLanguages) throws IOException {
        var pending = discord.takeTranslationSelection(discordUserId, previewId);
        if (pending.isEmpty()) return Optional.empty();
        var lookup = pending.get();
        return Optional.of(completeLookup(discordUserId, lookup.reservation(), lookup.word(),
                lookup.responseLanguage(), translationLanguages, lookup.context()));
    }

    private Preview completeLookup(String discordUserId, DraftReservation reservation, String word,
                                   String responseLanguage, List<String> translationLanguages, String context) throws IOException {
        LookupDTO result = gemini.lookup(word, responseLanguage, translationLanguages, context);
        if (result.Front() == null || result.Front().isBlank()) {
            throw new IOException("Lookup did not produce a definition");
        }
        // The exact user input is the sort key and the word displayed in the preview.
        var draft = new LookupDTO(result.Front(), word, result.Metadata(), result.Example(),
                result.OccurrenceIndices(), result.Synonyms(), result.PartOfSpeech(), result.Classifiers(),
                result.Translations(), result.Etymology());
        if (!discord.completeDraft(discordUserId, reservation, json.writeValueAsString(draft))) {
            throw new PreviewSupersededException();
        }
        return toPreview(reservation.id(), draft, reservation.flashcardUserId());
    }

    @Override
    public Optional<Preview> preview(String discordUserId, String previewId) {
        return discord.draft(discordUserId, previewId).map(stored ->
                toPreview(previewId, json.readValue(stored.json(), LookupDTO.class), stored.flashcardUserId()));
    }

    @Override
    public SaveResult save(String discordUserId, String previewId, int deckId) {
        var draft = discord.draft(discordUserId, previewId);
        if (draft.isEmpty()) return SaveResult.PREVIEW_UNAVAILABLE;
        var stored = draft.get();
        String userId = stored.flashcardUserId();
        if (!data.ownsDeck(deckId, userId)) return SaveResult.DECK_UNAVAILABLE;

        LookupDTO fields = json.readValue(stored.json(), LookupDTO.class);
        if (FlashcardCreation.validationError(deckId, fields.Front(), fields.Back()) != null) {
            return SaveResult.PREVIEW_UNAVAILABLE;
        }
        var card = FlashcardCreation.newCard(deckId, fields.Front(), fields.Back());
        card.setMetadata(fields.Metadata());
        card.setExample(fields.Example());
        card.setOccurrenceIndices(fields.OccurrenceIndices());
        card.setSynonyms(fields.Synonyms());
        card.setPartOfSpeech(fields.PartOfSpeech());
        card.setClassifiers(fields.Classifiers());
        card.setEtymology(fields.Etymology());
        card.setTranslations(fields.Translations());
        try {
            return data.addFlashcard(card, userId) ? SaveResult.SAVED : SaveResult.DUPLICATE;
        } catch (TransactionCanceledException e) {
            // The deck may have been deleted between the preliminary check and the transaction.
            if (!data.ownsDeck(deckId, userId)) return SaveResult.DECK_UNAVAILABLE;
            throw e;
        }
    }

    private Preview toPreview(String id, LookupDTO draft, String userId) {
        var decks = data.getDecksByUserId(userId).stream()
                .map(deck -> new DeckChoice(deck.deckId(), deck.name()))
                .sorted(Comparator.comparing(DeckChoice::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparingInt(DeckChoice::id))
                .toList();
        return new Preview(id, draft.Back(), draft.Front(), draft.Example(), draft.Synonyms(), draft.PartOfSpeech(),
                draft.Translations(), draft.Etymology(), decks);
    }
}
