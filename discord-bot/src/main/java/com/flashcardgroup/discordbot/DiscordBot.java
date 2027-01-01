package com.flashcardgroup.discordbot;

import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

public final class DiscordBot {
    private static final int PAGE_SIZE = 25;
    private static final int MAX_MESSAGE_LENGTH = 2000;
    private static final String WORD_LANGUAGE = "word_language";
    private static final String MULTIPLE_LANGUAGES = "multiple";
    private static final Map<String, String> LANGUAGES = Map.of(
            "en", "English", "ru", "Russian", "es", "Spanish", "fr", "French",
            "de", "German", "ua", "Ukrainian");
    private static final String PREVIEW_UNAVAILABLE = "This preview is unavailable. Run /lookup to make a new one.";
    private static final String ALREADY_LINKED = "A Flashcard account is already linked. Use /unlink to disconnect it.";
    private final DiscordFlashcards flashcards;
    private final String connectUrl;

    public DiscordBot(DiscordFlashcards flashcards, URI publicBaseUrl) {
        if (!"https".equals(publicBaseUrl.getScheme()) || publicBaseUrl.getHost() == null
                || publicBaseUrl.getUserInfo() != null || publicBaseUrl.getQuery() != null
                || publicBaseUrl.getFragment() != null
                || !List.of("", "/").contains(publicBaseUrl.getPath())) {
            throw new IllegalArgumentException("DISCORD_PUBLIC_BASE_URL must be an HTTPS origin");
        }
        this.flashcards = flashcards;
        this.connectUrl = publicBaseUrl.resolve("/discord/connect").toString();
    }

    public Message reply(JsonNode interaction) throws IOException {
        String userId = interaction.path("member").path("user").path("id")
                .asString(interaction.path("user").path("id").asString(""));
        if (!userId.matches("[0-9]{1,20}")) {
            return Message.text("Discord did not identify the user for this request.");
        }
        JsonNode data = interaction.path("data");
        if (interaction.path("type").asInt() == 3) {
            return component(userId, data);
        }
        return switch (data.path("name").asString("")) {
            case "link" -> link(userId, option(data, "code"));
            case "unlink" -> Message.text(flashcards.unlink(userId)
                    ? "Your Flashcard account was disconnected."
                    : "There is no Flashcard account linked to this Discord account.");
            case "lookup" -> lookup(userId, data);
            default -> Message.text("This command is unavailable.");
        };
    }

    public static boolean updatesOriginalMessage(JsonNode interaction) {
        String id = interaction.path("data").path("custom_id").asString("");
        return interaction.path("type").asInt() == 3 && (id.startsWith("page:") || id.startsWith("translations:"));
    }

    private Message link(String userId, String code) {
        if (code.isEmpty()) {
            return connectMessage(userId);
        }
        return switch (flashcards.link(userId, code)) {
            case LINKED -> Message.text("Your Flashcard account is linked. Try /lookup.");
            case ALREADY_LINKED -> Message.text(ALREADY_LINKED);
            case INVALID_CODE -> Message.text("That code is invalid, expired, or already used. Run /link for a new code.");
        };
    }

    private Message connectMessage(String userId) {
        var challenge = flashcards.beginLink(userId);
        if (challenge.isEmpty()) return Message.text(ALREADY_LINKED);
        String url = connectUrl + "#discordUserId=" + userId + "&challenge=" + challenge.get();
        return new Message("Sign in to Flashcard to get a one-time code, then submit it with /link.",
                List.of(row(Map.of("type", 2, "style", 5, "label", "Connect Flashcard", "url", url))));
    }

    private Message lookup(String userId, JsonNode data) throws IOException {
        String word = option(data, "word");
        if (word.isBlank() || word.getBytes(StandardCharsets.UTF_8).length > 1024) {
            return Message.text("Enter a word or phrase that fits in 1,024 UTF-8 bytes.");
        }
        String context = option(data, "context");
        if (context.codePointCount(0, context.length()) > 1000) {
            return Message.text("Context must be at most 1,000 characters.");
        }
        if (context.isBlank()) context = null;
        String responseLanguage = option(data, "response-language").strip().toLowerCase(Locale.ROOT);
        if (responseLanguage.isEmpty()) {
            responseLanguage = WORD_LANGUAGE;
        }
        if (!WORD_LANGUAGE.equals(responseLanguage) && !LANGUAGES.containsKey(responseLanguage)) {
            return Message.text("Choose a language from the response-language menu.");
        }
        String translationLanguage = option(data, "translate-into");
        if (MULTIPLE_LANGUAGES.equals(translationLanguage)) {
            return flashcards.beginTranslationSelection(userId, word, responseLanguage, context)
                    .map(DiscordBot::chooseTranslations).orElseGet(() -> connectMessage(userId));
        }
        if (!translationLanguage.isEmpty() && !LANGUAGES.containsKey(translationLanguage)) {
            return Message.text("Choose a language from the translate-into menu.");
        }
        List<String> translationLanguages = translationLanguage.isEmpty() ? List.of() : List.of(translationLanguage);
        try {
            return flashcards.lookup(userId, word, responseLanguage, translationLanguages, context)
                    .map(preview -> showPreview(preview, 0))
                    .orElseGet(() -> connectMessage(userId));
        } catch (DiscordFlashcards.PreviewSupersededException e) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
    }

    private Message component(String userId, JsonNode data) throws IOException {
        String[] action = data.path("custom_id").asString("").split(":", -1);
        if (action.length < 2 || !action[1].matches("[a-f0-9]{32}")) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
        try {
            if (action.length == 3 && action[0].equals("page")) {
                int page = Integer.parseInt(action[2]);
                return flashcards.preview(userId, action[1]).map(preview -> showPreview(preview, page))
                        .orElseGet(() -> Message.text(PREVIEW_UNAVAILABLE));
            }
            if (action.length == 2 && action[0].equals("translations")) {
                return lookupWithSelectedTranslations(userId, action[1], data.path("values"));
            }
            if (action.length == 2 && action[0].equals("save") && data.path("values").size() == 1) {
                int deckId = Integer.parseInt(data.path("values").path(0).asString(""));
                return switch (flashcards.save(userId, action[1], deckId)) {
                    case SAVED -> Message.text("Card added to your deck.");
                    case DUPLICATE -> Message.text("This card is already in that deck.");
                    case DECK_UNAVAILABLE -> Message.text("That deck is unavailable. Run /lookup to refresh your decks.");
                    case PREVIEW_UNAVAILABLE -> Message.text(PREVIEW_UNAVAILABLE);
                };
            }
        } catch (NumberFormatException ignored) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
        return Message.text(PREVIEW_UNAVAILABLE);
    }

    private Message lookupWithSelectedTranslations(String userId, String id, JsonNode selections) throws IOException {
        var languages = new ArrayList<String>();
        for (JsonNode selection : selections) {
            languages.add(selection.asString(""));
        }
        if (languages.isEmpty() || languages.size() > LANGUAGES.size()
                || !LANGUAGES.keySet().containsAll(languages)) {
            return chooseTranslations(id);
        }
        try {
            return flashcards.lookupWithSelectedTranslations(userId, id, languages.stream().distinct().toList())
                    .map(preview -> showPreview(preview, 0)).orElseGet(() -> Message.text(PREVIEW_UNAVAILABLE));
        } catch (DiscordFlashcards.PreviewSupersededException e) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
    }

    private static Message chooseTranslations(String id) {
        var options = LANGUAGES.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .map(language -> Map.of("label", language.getValue(), "value", language.getKey()))
                .toList();
        return new Message("Select the languages you want to translate into.",
                List.of(row(Map.of("type", 3, "custom_id", "translations:" + id, "min_values", 1,
                        "max_values", options.size(), "placeholder", "Choose translation languages", "options", options))));
    }

    private static Message showPreview(DiscordFlashcards.Preview preview, int requestedPage) {
        StringBuilder content = new StringBuilder();
        content.append("**").append(excerpt(preview.word(), 260)).append("**");
        if (preview.partOfSpeech() != null && !preview.partOfSpeech().isBlank()) {
            content.append(" · ").append(excerpt(preview.partOfSpeech(), 80));
        }
        content.append("\n").append(excerpt(preview.definition(), 900));
        if (preview.synonyms() != null && !preview.synonyms().isBlank()) {
            content.append("\n\n**Synonyms**\n").append(excerpt(preview.synonyms(), 350));
        }
        if (preview.etymology() != null && !preview.etymology().isBlank()) {
            content.append("\n\n**Etymology**\n").append(excerpt(preview.etymology(), 350));
        }
        if (preview.translations() != null) {
            String translations = preview.translations().entrySet().stream()
                    .filter(entry -> entry.getValue() != null && !entry.getValue().isBlank())
                    .map(entry -> LANGUAGES.getOrDefault(entry.getKey(), entry.getKey())
                            + ": " + excerpt(entry.getValue(), 100))
                    .collect(Collectors.joining("\n"));
            if (!translations.isEmpty()) {
                content.append("\n\n**Translations**\n").append(translations);
            }
        }
        if (preview.example() != null && !preview.example().isBlank()) {
            content.append("\n\n**Example**\n").append(excerpt(preview.example(), 500));
        }
        List<DiscordFlashcards.DeckChoice> decks = preview.decks();
        if (decks.isEmpty()) {
            String instruction = "\n\nCreate a deck in Flashcard, then run /lookup again to save this card.";
            return Message.text(excerpt(content.toString(), MAX_MESSAGE_LENGTH - instruction.length()) + instruction);
        }

        int lastPage = (decks.size() - 1) / PAGE_SIZE;
        int page = Math.clamp(requestedPage, 0, lastPage);
        int start = page * PAGE_SIZE;
        var options = decks.subList(start, Math.min(start + PAGE_SIZE, decks.size())).stream()
                .map(deck -> Map.of("label", excerpt(deck.name(), 100), "value", Integer.toString(deck.id()),
                        "description", "Deck " + deck.id()))
                .toList();
        var rows = new ArrayList<Map<String, Object>>();
        rows.add(row(Map.of("type", 3, "custom_id", "save:" + preview.id(),
                "placeholder", "Choose a deck to save", "options", options)));
        if (lastPage > 0) {
            var buttons = new ArrayList<Map<String, Object>>();
            if (page > 0) buttons.add(pageButton("Previous decks", preview.id(), page - 1));
            if (page < lastPage) buttons.add(pageButton("Next decks", preview.id(), page + 1));
            rows.add(Map.of("type", 1, "components", buttons));
        }
        return new Message(excerpt(content.toString(), MAX_MESSAGE_LENGTH), rows);
    }

    private static String option(JsonNode data, String name) {
        for (JsonNode option : data.path("options")) {
            if (name.equals(option.path("name").asString(""))) {
                return option.path("value").asString("");
            }
        }
        return "";
    }

    private static Map<String, Object> row(Map<String, Object> component) {
        return Map.of("type", 1, "components", List.of(component));
    }

    private static Map<String, Object> pageButton(String label, String previewId, int page) {
        return Map.of("type", 2, "style", 2, "label", label, "custom_id", "page:" + previewId + ":" + page);
    }

    private static String excerpt(String text, int length) {
        if (text.length() <= length) return text;
        int end = length - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }

    public record Message(String content, List<Map<String, Object>> components,
                          Map<String, List<String>> allowed_mentions) {
        Message(String content, List<Map<String, Object>> components) {
            this(content, components, Map.of("parse", List.of()));
        }

        public static Message text(String content) {
            return new Message(content, List.of());
        }
    }
}
