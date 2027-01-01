package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordFlashcards;
import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository.DraftReservation;
import com.flashcardgroup.flashcard_backend.service.DataService;
import com.flashcardgroup.flashcard_backend.service.FlashcardCreation;
import com.flashcardgroup.flashcard_backend.service.OpenAIWebLookupService;
import com.flashcardgroup.flashcard_backend.dto.WebLookupResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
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
    private final OpenAIWebLookupService lookup;
    private final ObjectMapper json;

    DiscordFlashcardService(DiscordRepository discord, DataService data, OpenAIWebLookupService lookup, ObjectMapper json) {
        this.discord = discord;
        this.data = data;
        this.lookup = lookup;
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
    public Optional<Preview> lookup(String discordUserId, String word, String wordLanguage, String responseLanguage,
                                    List<String> translationLanguages, String context) throws IOException {
        var pending = discord.beginDraft(discordUserId);
        if (pending.isEmpty()) return Optional.empty();
        return Optional.of(completeLookup(discordUserId, pending.get(), word, wordLanguage, responseLanguage, translationLanguages, context));
    }

    @Override
    public Optional<String> beginTranslationSelection(String discordUserId, String word, String wordLanguage, String responseLanguage, String context) {
        return discord.beginTranslationSelection(discordUserId, word, wordLanguage, responseLanguage, context);
    }

    @Override
    public Optional<Preview> lookupWithSelectedTranslations(String discordUserId, String previewId,
                                                            List<String> translationLanguages) throws IOException {
        var pending = discord.takeTranslationSelection(discordUserId, previewId);
        if (pending.isEmpty()) return Optional.empty();
        var lookup = pending.get();
        return Optional.of(completeLookup(discordUserId, lookup.reservation(), lookup.word(),
                lookup.wordLanguage(), lookup.responseLanguage(), translationLanguages, lookup.context()));
    }

    private Preview completeLookup(String discordUserId, DraftReservation reservation, String word, String wordLanguage,
                                   String responseLanguage, List<String> translationLanguages, String context) throws IOException {
        WebLookupResponse researched = lookup.lookup(word, wordLanguage, responseLanguage, translationLanguages, context);
        List<String> sources = researched.parts().stream().flatMap(part -> part.citations().stream())
                .map(WebLookupResponse.Citation::url).distinct().toList();
        var check = researched.wordCheck();
        if (researched.card() == null || check == null || !"valid".equals(check.status()) ||
                researched.card().Front() == null || researched.card().Front().isBlank()) {
            String suggestion = check == null ? null : check.suggestion();
            String message = check != null && "possible_misspelling".equals(check.status())
                    ? "Possible misspelling." : "The word could not be verified or a card preview is unavailable.";
            throw new LookupWarning(message, suggestion, wordLanguage, responseLanguage, translationLanguages, context, sources);
        }
        LookupDTO result = researched.card();
        // The exact user input is the sort key and the word displayed in the preview.
        var draft = new LookupDTO(result.Front(), word, result.Metadata(), result.Example(),
                result.OccurrenceIndices(), result.Synonyms(), result.PartOfSpeech(), result.Classifiers(),
                result.Translations(), result.Etymology());
        if (!discord.completeDraft(discordUserId, reservation, json.writeValueAsString(new DiscordDraft(draft, sources)))) {
            throw new PreviewSupersededException();
        }
        return toPreview(reservation.id(), draft, true, sources, reservation.flashcardUserId());
    }

    @Override
    public Optional<Preview> preview(String discordUserId, String previewId) {
        return discord.draft(discordUserId, previewId).map(stored -> {
            var draft = readDraft(stored.json());
            return toPreview(previewId, draft.card(), json.readTree(stored.json()).has("Card"), draft.sources(), stored.flashcardUserId());
        });
    }

    @Override
    public SaveResult save(String discordUserId, String previewId, int deckId) {
        var draft = discord.draft(discordUserId, previewId);
        if (draft.isEmpty()) return SaveResult.PREVIEW_UNAVAILABLE;
        var stored = draft.get();
        String userId = stored.flashcardUserId();
        if (!data.ownsDeck(deckId, userId)) return SaveResult.DECK_UNAVAILABLE;

        LookupDTO fields = readDraft(stored.json()).card();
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

    private record DiscordDraft(@JsonProperty("Card") LookupDTO card, @JsonProperty("Sources") List<String> sources) {}

    private DiscordDraft readDraft(String text) {
        var root = json.readTree(text);
        if (!root.has("Card")) return new DiscordDraft(json.readValue(text, LookupDTO.class), List.of());
        var draft = json.readValue(text, DiscordDraft.class);
        return new DiscordDraft(draft.card(), draft.sources() == null ? List.of() : draft.sources());
    }

    private Preview toPreview(String id, LookupDTO draft, boolean wordChecked, List<String> sources, String userId) {
        var decks = data.getDecksByUserId(userId).stream()
                .map(deck -> new DeckChoice(deck.deckId(), deck.name()))
                .sorted(Comparator.comparing(DeckChoice::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparingInt(DeckChoice::id))
                .toList();
        return new Preview(id, draft.Back(), draft.Front(), draft.Example(), draft.Synonyms(), draft.PartOfSpeech(),
                draft.Translations(), draft.Etymology(), wordChecked, sources, decks);
    }
}
