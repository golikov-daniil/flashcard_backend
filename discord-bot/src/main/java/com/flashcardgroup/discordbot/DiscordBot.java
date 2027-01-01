package com.flashcardgroup.discordbot;

import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
    private final ConcurrentHashMap<String, RetryState> retryStates = new ConcurrentHashMap<>();
    private record RetryState(String userId, String word, String wordLanguage, String responseLanguage,
                              List<String> translations, String context, long expiresAt) {}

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
        return interaction.path("type").asInt() == 3 && (id.startsWith("page:") || id.startsWith("card:") || id.startsWith("sources:") || id.startsWith("translations:"));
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
        String wordLanguage = option(data, "word-language").strip().toLowerCase(Locale.ROOT);
        if (!wordLanguage.isEmpty() && !LANGUAGES.containsKey(wordLanguage)) {
            return Message.text("Choose a language from the word-language menu.");
        }
        if (wordLanguage.isEmpty()) wordLanguage = null;
        else if (wordLanguage.equals("ua")) wordLanguage = "uk";
        String responseLanguage = option(data, "response-language").strip().toLowerCase(Locale.ROOT);
        if (responseLanguage.isEmpty()) {
            responseLanguage = WORD_LANGUAGE;
        }
        if (!WORD_LANGUAGE.equals(responseLanguage) && !LANGUAGES.containsKey(responseLanguage)) {
            return Message.text("Choose a language from the response-language menu.");
        }
        String translationLanguage = option(data, "translate-into");
        if (MULTIPLE_LANGUAGES.equals(translationLanguage)) {
            return flashcards.beginTranslationSelection(userId, word, wordLanguage, responseLanguage, context)
                    .map(DiscordBot::chooseTranslations).orElseGet(() -> connectMessage(userId));
        }
        if (!translationLanguage.isEmpty() && !LANGUAGES.containsKey(translationLanguage)) {
            return Message.text("Choose a language from the translate-into menu.");
        }
        List<String> translationLanguages = translationLanguage.isEmpty() ? List.of() : List.of(translationLanguage);
        try {
            return flashcards.lookup(userId, word, wordLanguage, responseLanguage, translationLanguages, context)
                    .map(preview -> showPreview(preview, 0))
                    .orElseGet(() -> connectMessage(userId));
        } catch (DiscordFlashcards.PreviewSupersededException e) {
            return Message.text(PREVIEW_UNAVAILABLE);
        } catch (DiscordFlashcards.LookupWarning e) {
            return warning(userId, e);
        }
    }

    private Message component(String userId, JsonNode data) throws IOException {
        String[] action = data.path("custom_id").asString("").split(":", -1);
        if (action.length == 2 && action[0].equals("retry")) return retry(userId, action[1]);
        if (action.length < 2 || !action[1].matches("[a-f0-9]{32}")) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
        try {
            if (action.length == 3 && action[0].equals("page")) {
                int page = Integer.parseInt(action[2]);
                return flashcards.preview(userId, action[1]).map(preview -> showPreview(preview, page))
                        .orElseGet(() -> Message.text(PREVIEW_UNAVAILABLE));
            }
            if (action.length == 4 && action[0].equals("card")) {
                int cardPage = Integer.parseInt(action[2]), deckPage = Integer.parseInt(action[3]);
                return flashcards.preview(userId, action[1]).map(preview -> showPreview(preview, deckPage, cardPage))
                        .orElseGet(() -> Message.text(PREVIEW_UNAVAILABLE));
            }
            if (action.length == 3 && action[0].equals("sources")) {
                int page = Integer.parseInt(action[2]);
                return flashcards.preview(userId, action[1]).map(preview -> showSources(preview, page))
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
        } catch (DiscordFlashcards.LookupWarning e) {
            return warning(userId, e);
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
        return showPreview(preview, requestedPage, 0);
    }

    private static Message showPreview(DiscordFlashcards.Preview preview, int requestedDeckPage, int requestedCardPage) {
        var sources = safeSources(preview.sources());
        var pages = cardPages(preview, sources);
        int cardPage = Math.clamp(requestedCardPage, 0, pages.size() - 1);
        String content = pages.get(cardPage);
        List<DiscordFlashcards.DeckChoice> decks = preview.decks();
        var rows = new ArrayList<Map<String, Object>>();
        int deckPage = 0, lastDeckPage = 0;
        if (decks.isEmpty()) {
            content += "\n\nCreate a deck in Flashcard, then run /lookup again to save this card.";
        } else {
            lastDeckPage = (decks.size() - 1) / PAGE_SIZE;
            deckPage = Math.clamp(requestedDeckPage, 0, lastDeckPage);
            int start = deckPage * PAGE_SIZE;
            var options = decks.subList(start, Math.min(start + PAGE_SIZE, decks.size())).stream()
                    .map(deck -> Map.of("label", excerpt(deck.name(), 100), "value", Integer.toString(deck.id()),
                            "description", "Deck " + deck.id())).toList();
            rows.add(row(Map.of("type", 3, "custom_id", "save:" + preview.id(),
                    "placeholder", "Choose a deck to save", "options", options)));
        }
        var buttons = new ArrayList<Map<String, Object>>();
        if (cardPage > 0) buttons.add(cardButton("Previous details", preview.id(), cardPage - 1, deckPage));
        if (cardPage + 1 < pages.size()) buttons.add(cardButton("More details", preview.id(), cardPage + 1, deckPage));
        if (deckPage > 0) buttons.add(cardButton("Previous decks", preview.id(), cardPage, deckPage - 1));
        if (deckPage < lastDeckPage) buttons.add(cardButton("Next decks", preview.id(), cardPage, deckPage + 1));
        if (!sources.isEmpty()) buttons.add(Map.of("type", 2, "style", 2, "label", "View sources", "custom_id", "sources:" + preview.id() + ":0"));
        if (!buttons.isEmpty()) rows.add(Map.of("type", 1, "components", buttons));
        return new Message(content, rows);
    }

    private static Map<String, Object> cardButton(String label, String id, int cardPage, int deckPage) {
        return Map.of("type", 2, "style", 2, "label", label, "custom_id", "card:" + id + ":" + cardPage + ":" + deckPage);
    }

    private static List<String> cardPages(DiscordFlashcards.Preview preview, List<String> sources) {
        String header = "**" + excerpt(preview.word(), 120) + "**" +
                (preview.partOfSpeech() == null || preview.partOfSpeech().isBlank() ? "" : " · " + excerpt(preview.partOfSpeech(), 80)) +
                (preview.wordChecked() ? "\nWord check: valid (estimate)" : "");
        var pages = new ArrayList<String>();
        String reference = sources.isEmpty() ? "\nUnverified — no source citations were found."
                : inlineSources(sources);
        addCardSection(pages, header, "", preview.definition(), reference);
        addCardSection(pages, header, "Synonyms", preview.synonyms(), "");
        addCardSection(pages, header, "Etymology", preview.etymology(), sources.isEmpty() ? "" : reference);
        if (preview.translations() != null) {
            String translations = preview.translations().entrySet().stream()
                    .filter(entry -> entry.getValue() != null && !entry.getValue().isBlank())
                    .map(entry -> LANGUAGES.getOrDefault(entry.getKey(), entry.getKey()) + ": " + entry.getValue())
                    .collect(Collectors.joining("\n"));
            addCardSection(pages, header, "Translations", translations, "");
        }
        addCardSection(pages, header, "Example", preview.example(), "");
        return pages.isEmpty() ? List.of(header) : pages;
    }

    private static void addCardSection(List<String> pages, String header, String title, String text, String reference) {
        if (text == null || text.isBlank()) return;
        String label = title.isEmpty() ? "" : "**" + title + "**\n";
        int limit = Math.max(80, 1750 - header.length() - label.length() - reference.length());
        int offset = 0;
        while (offset < text.length()) {
            int end = Math.min(text.length(), offset + limit);
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            String section = label + text.substring(offset, end) + reference;
            if (pages.isEmpty() || pages.getLast().length() + section.length() + 2 > 1800) {
                pages.add(header + "\n" + section);
            } else {
                int last = pages.size() - 1;
                pages.set(last, pages.get(last) + "\n\n" + section);
            }
            offset = end;
        }
    }

    private static String inlineSources(List<String> sources) {
        var result = new StringBuilder(" (Search sources: ");
        int included = 0;
        for (int i = 0; i < sources.size(); i++) {
            String link = reference(sources.get(i), i + 1);
            if (result.length() + link.length() + 4 > 1300) continue;
            if (included++ > 0) result.append(" ");
            result.append(link);
        }
        if (included < sources.size()) result.append(" …");
        return result.append(")").toString();
    }

    private static List<String> safeSources(List<String> sources) {
        if (sources == null) return List.of();
        return sources.stream().filter(value -> {
            if (value == null || value.length() > 1200) return false;
            try {
                URI uri = URI.create(value);
                return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())) &&
                        uri.getHost() != null && uri.getUserInfo() == null && !value.contains(" ");
            } catch (IllegalArgumentException e) { return false; }
        }).distinct().toList();
    }

    private static String reference(String url, int number) {
        return url.contains(")") ? "[" + number + "] <" + url + ">" : "[" + number + "](" + url + ")";
    }

    private static Message showSources(DiscordFlashcards.Preview preview, int requestedPage) {
        var sources = safeSources(preview.sources());
        if (sources.isEmpty()) return Message.text("No source citations were found for this lookup.");
        var pages = new ArrayList<String>();
        boolean omitted = preview.sources() != null && preview.sources().stream().distinct().count() > sources.size();
        String heading = omitted ? "**Sources** (some links could not be displayed safely)\n" : "**Sources**\n";
        var current = new StringBuilder(heading);
        for (int i = 0; i < sources.size(); i++) {
            String line = reference(sources.get(i), i + 1) + "\n";
            if (current.length() + line.length() > 1800) { pages.add(current.toString()); current = new StringBuilder(heading); }
            current.append(line);
        }
        pages.add(current.toString());
        int page = Math.clamp(requestedPage, 0, pages.size() - 1);
        var buttons = new ArrayList<Map<String, Object>>();
        if (page > 0) buttons.add(Map.of("type", 2, "style", 2, "label", "Previous sources", "custom_id", "sources:" + preview.id() + ":" + (page - 1)));
        if (page + 1 < pages.size()) buttons.add(Map.of("type", 2, "style", 2, "label", "Next sources", "custom_id", "sources:" + preview.id() + ":" + (page + 1)));
        buttons.add(pageButton("Back to card", preview.id(), 0));
        return new Message(pages.get(page), List.of(Map.of("type", 1, "components", buttons)));
    }

    private Message warning(String userId, DiscordFlashcards.LookupWarning warning) {
        StringBuilder text = new StringBuilder(warning.getMessage());
        if (warning.suggestion != null && !warning.suggestion.isBlank())
            text.append(" Suggested spelling: **").append(excerpt(warning.suggestion, 200)).append("**.");
        var sources = safeSources(warning.sources);
        if (!sources.isEmpty()) text.append(" ").append(reference(sources.getFirst(), 1));
        else text.append(" No source citations were found.");
        String id = retryId(userId, warning);
        if (id == null) {
            if (warning.suggestion != null && !warning.suggestion.isBlank()) text.append(" Run /lookup with the suggested spelling to try again.");
            return Message.text(text.toString());
        }
        return new Message(text.toString(), List.of(row(Map.of("type", 2, "style", 2, "label", "Look up suggested spelling", "custom_id", id))));
    }

    private String retryId(String userId, DiscordFlashcards.LookupWarning warning) {
        if (warning.suggestion == null || warning.suggestion.isBlank() ||
                warning.suggestion.getBytes(StandardCharsets.UTF_8).length > 1024) return null;
        long now = Instant.now().getEpochSecond();
        retryStates.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
        if (retryStates.size() >= 1024) return null;
        String id = UUID.randomUUID().toString().replace("-", "");
        retryStates.put(id, new RetryState(userId, warning.suggestion, warning.wordLanguage, warning.responseLanguage,
                List.copyOf(warning.translations), warning.context, now + 900));
        return "retry:" + id;
    }

    private Message retry(String userId, String id) throws IOException {
        if (!id.matches("[a-f0-9]{32}")) return Message.text(PREVIEW_UNAVAILABLE);
        var retry = retryStates.get(id);
        if (retry == null || !retry.userId().equals(userId) || retry.expiresAt() <= Instant.now().getEpochSecond()) {
            return Message.text(PREVIEW_UNAVAILABLE);
        }
        try {
            return flashcards.lookup(userId, retry.word(), retry.wordLanguage(), retry.responseLanguage(),
                    retry.translations(), retry.context()).map(preview -> showPreview(preview, 0))
                    .orElseGet(() -> connectMessage(userId));
        } catch (DiscordFlashcards.PreviewSupersededException e) { return Message.text(PREVIEW_UNAVAILABLE); }
          catch (DiscordFlashcards.LookupWarning e) { return warning(userId, e); }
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
