package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordBot;
import com.flashcardgroup.discordbot.DiscordWebhookClient;
import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.model.Deck;
import com.flashcardgroup.flashcard_backend.model.Flashcard;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import com.flashcardgroup.flashcard_backend.security.JwtService;
import com.flashcardgroup.flashcard_backend.service.DataService;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "discord.enabled=true", "discord.application-id=1234", "discord.public-base-url=https://api.example.test"
})
@AutoConfigureMockMvc
class DiscordFlowTest {
    private static final KeyPair DISCORD_KEY = keyPair();
    private static final String USER = "123";
    private static final String DISCORD_USER = "456";
    private static final String CODE = "a".repeat(32);
    private static final String PREVIEW = "b".repeat(32);
    private static final String CHALLENGE = "c".repeat(32);

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;

    @MockitoBean DiscordRepository repository;
    @MockitoBean DiscordWebhookClient webhook;
    @MockitoBean GeminiService gemini;
    @MockitoBean DataService data;

    @DynamicPropertySource
    static void discordKey(DynamicPropertyRegistry registry) {
        byte[] encoded = DISCORD_KEY.getPublic().getEncoded();
        registry.add("discord.public-key", () -> HexFormat.of().formatHex(encoded, encoded.length - 32, encoded.length));
    }

    @Test
    void verifiesRawSignatureAndRejectsStaleRequests() throws Exception {
        mvc.perform(post("/discord/interactions").contentType(APPLICATION_JSON).content("{\"type\":1}"))
                .andExpect(status().isUnauthorized());
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        mvc.perform(post("/discord/interactions").contentType(APPLICATION_JSON)
                        .header("X-Signature-Timestamp", timestamp)
                        .header("X-Signature-Ed25519", sign(timestamp, "{\"type\":1}"))
                        .content("{ \"type\":1}"))
                .andExpect(status().isUnauthorized());
        dispatch("{\"type\":1}", Instant.now().minusSeconds(600)).andExpect(status().isUnauthorized());
        dispatch("{\"type\":1}", Instant.now()).andExpect(status().isOk()).andExpect(jsonPath("$.type").value(1));
        verifyNoInteractions(repository, gemini, data, webhook);
    }

    @Test
    void linkUsesJwtSubjectAndVerifiedDiscordUser() throws Exception {
        mvc.perform(get("/discord/connect")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        String authorization = "Bearer " + jwt.generateToken(USER, "reader", 60);
        mvc.perform(post("/discord/link-code").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/discord/link-code").contentType(APPLICATION_JSON).content("{}")
                        .header("Authorization", authorization))
                .andExpect(status().isBadRequest());

        when(repository.beginLink(DISCORD_USER)).thenReturn(Optional.of(CHALLENGE));
        dispatch(command("initial", "link", List.of()), Instant.now())
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.flags").value(64));
        assertThat(message("initial").components().toString())
                .contains("https://api.example.test/discord/connect#discordUserId=456&challenge=" + CHALLENGE);

        String challengeBody = json.writeValueAsString(Map.of("discordUserId", DISCORD_USER, "challenge", CHALLENGE));
        when(repository.issueCode(DISCORD_USER, CHALLENGE, USER)).thenReturn(Optional.of(CODE), Optional.empty());
        mvc.perform(post("/discord/link-code").contentType(APPLICATION_JSON).content(challengeBody)
                        .header("Authorization", authorization))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(CODE));
        mvc.perform(post("/discord/link-code").contentType(APPLICATION_JSON).content(challengeBody)
                        .header("Authorization", authorization))
                .andExpect(status().isGone());

        when(repository.claimCode(DISCORD_USER, CODE)).thenReturn(DiscordRepository.ClaimResult.LINKED);
        dispatch(command("claimed", "link", List.of(Map.of("name", "code", "value", CODE))), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("claimed").content()).contains("account is linked");
        verify(repository).claimCode(DISCORD_USER, CODE);
    }

    @Test
    void previewsExactWordAndSavesTheStoredResultThroughTheOwnedDeckPath() throws Exception {
        String word = "schlüpfte";
        String context = "Sie schlüpfte hinein.";
        LookupDTO generated = new LookupDTO("gelangte hindurch", "a different back", "", "Sie schlüpfte hinein.",
                "1", "glitt", "verb", "", Map.of("fr", "se glissa"), "From German schlüpfen");
        var reservation = new DiscordRepository.DraftReservation(PREVIEW, USER);
        when(repository.beginDraft(DISCORD_USER)).thenReturn(Optional.of(reservation));
        when(gemini.lookup(word, "de", List.of("fr"), context)).thenReturn(generated);
        when(repository.completeDraft(eq(DISCORD_USER), eq(reservation), anyString())).thenReturn(true);
        when(data.getDecksByUserId(USER)).thenReturn(IntStream.rangeClosed(1, 26)
                .mapToObj(id -> new Deck(id, USER, "Vocabulary %02d".formatted(id), null, 0)).toList());

        dispatch(command("lookup", "lookup", List.of(Map.of("name", "word", "value", word),
                Map.of("name", "response-language", "value", "de"), Map.of("name", "translate-into", "value", "fr"),
                Map.of("name", "context", "value", context))),
                Instant.now())
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(5))
                .andExpect(jsonPath("$.data.flags").value(64));
        DiscordBot.Message preview = message("lookup");
        var wire = json.valueToTree(preview);
        assertThat(preview.content()).contains(word, "gelangte hindurch", "Sie schlüpfte hinein.",
                "**Synonyms**\nglitt", "French: se glissa", "From German schlüpfen");
        var menu = wire.path("components").path(0).path("components").path(0);
        assertThat(menu.path("options").size()).isEqualTo(25);
        assertThat(menu.path("custom_id").asString()).isEqualTo("save:" + PREVIEW);

        var stored = ArgumentCaptor.forClass(String.class);
        verify(repository).completeDraft(eq(DISCORD_USER), eq(reservation), stored.capture());
        when(repository.draft(DISCORD_USER, PREVIEW))
                .thenReturn(Optional.of(new DiscordRepository.StoredDraft(USER, stored.getValue())));

        dispatch(component("next", "page:" + PREVIEW + ":1", List.of(), DISCORD_USER), Instant.now())
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(6));
        DiscordBot.Message nextMessage = message("next");
        assertThat(nextMessage.content()).contains("**Synonyms**\nglitt");
        var next = json.valueToTree(nextMessage);
        assertThat(next.path("components").path(0).path("components").path(0)
                .path("options").path(0).path("value").asString()).isEqualTo("26");

        when(data.ownsDeck(26, USER)).thenReturn(true);
        when(data.addFlashcard(any(), eq(USER))).thenReturn(true, false);
        for (String token : List.of("save", "repeat")) {
            dispatch(component(token, "save:" + PREVIEW, List.of("26"), DISCORD_USER), Instant.now())
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.flags").value(64));
            assertThat(message(token).content()).contains(token.equals("save") ? "Card added" : "already in");
        }

        var captured = ArgumentCaptor.forClass(Flashcard.class);
        verify(data, times(2)).addFlashcard(captured.capture(), eq(USER));
        Flashcard card = captured.getValue();
        assertThat(card.getDeckId()).isEqualTo(26);
        assertThat(card.getBack()).isEqualTo(word);
        assertThat(card.getFront()).isEqualTo(generated.Front());
        assertThat(card.getSynonyms()).isEqualTo(generated.Synonyms());
        assertThat(card.getEtymology()).isEqualTo(generated.Etymology());
        assertThat(card.getTranslations()).containsExactlyEntriesOf(generated.Translations());
        assertThat(card.getStage()).isEqualTo(1);
        assertThat(card.getLastReviewed()).isCloseTo(Instant.now().getEpochSecond(), org.assertj.core.data.Offset.offset(5L));
        verify(gemini, times(1)).lookup(word, "de", List.of("fr"), context);
    }

    @Test
    void multipleTranslationsArePickedTogetherBeforeCallingGemini() throws Exception {
        String context = "The dog ran home.";
        when(repository.beginTranslationSelection(DISCORD_USER, "dog", "word_language", context))
                .thenReturn(Optional.of(PREVIEW));
        dispatch(command("languages", "lookup", List.of(Map.of("name", "word", "value", "dog"),
                Map.of("name", "translate-into", "value", "multiple"),
                Map.of("name", "context", "value", context))), Instant.now()).andExpect(status().isOk());
        var menu = json.valueToTree(message("languages")).path("components").path(0).path("components").path(0);
        assertThat(menu.path("custom_id").asString()).isEqualTo("translations:" + PREVIEW);
        assertThat(menu.path("max_values").asInt()).isEqualTo(6);
        assertThat(menu.path("options").size()).isEqualTo(6);
        verifyNoInteractions(gemini);

        var reservation = new DiscordRepository.DraftReservation(PREVIEW, USER);
        when(repository.takeTranslationSelection(DISCORD_USER, PREVIEW))
                .thenReturn(Optional.of(new DiscordRepository.PendingLookup(reservation, "dog", "word_language", context)),
                        Optional.empty());
        when(gemini.lookup("dog", "word_language", List.of("ru", "fr"), context)).thenReturn(
                new LookupDTO("a domesticated animal", "dog", "", "", "", "", "", "",
                        Map.of("fr", "chien", "ru", "собака"), ""));
        when(repository.completeDraft(eq(DISCORD_USER), eq(reservation), anyString())).thenReturn(true);

        dispatch(component("chosen", "translations:" + PREVIEW, List.of("ru", "fr"), DISCORD_USER), Instant.now())
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(6));
        assertThat(message("chosen").content()).contains("Russian: собака", "French: chien");

        dispatch(component("stale", "translations:" + PREVIEW, List.of("ru", "fr"), DISCORD_USER), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("stale").content()).contains("preview is unavailable");
        verify(gemini, times(1)).lookup("dog", "word_language", List.of("ru", "fr"), context);
    }

    @Test
    void lookupWithoutLanguageOptionsDefaultsToWordLanguage() throws Exception {
        var reservation = new DiscordRepository.DraftReservation(PREVIEW, USER);
        when(repository.beginDraft(DISCORD_USER)).thenReturn(Optional.of(reservation));
        when(gemini.lookup("Hund", "word_language", List.of(), null)).thenReturn(
                new LookupDTO("ein domestiziertes Tier", "Hund", "", "", "", "", "", "", Map.of(), ""));
        when(repository.completeDraft(eq(DISCORD_USER), eq(reservation), anyString())).thenReturn(true);

        dispatch(command("default", "lookup", List.of(Map.of("name", "word", "value", "Hund"))), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("default").content()).contains("ein domestiziertes Tier").doesNotContain("**Synonyms**");
        verify(gemini).lookup("Hund", "word_language", List.of(), null);
    }

    @Test
    void rejectsContextLongerThanDiscordOptionLimit() throws Exception {
        dispatch(command("long-context", "lookup", List.of(Map.of("name", "word", "value", "dog"),
                Map.of("name", "context", "value", "a".repeat(1001)))), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("long-context").content()).contains("at most 1,000 characters");
        verifyNoInteractions(gemini);
    }

    @Test
    void unavailableDraftOrUnownedDeckCannotWrite() throws Exception {
        when(repository.draft("789", PREVIEW)).thenReturn(Optional.empty());

        dispatch(component("foreign", "save:" + PREVIEW, List.of("42"), "789"), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("foreign").content()).contains("preview is unavailable");

        String draft = json.writeValueAsString(new LookupDTO("a definition", "word", "", "", "", "", "", "", Map.of(), ""));
        when(repository.draft(DISCORD_USER, PREVIEW)).thenReturn(Optional.of(new DiscordRepository.StoredDraft(USER, draft)));

        dispatch(component("deck", "save:" + PREVIEW, List.of("42"), DISCORD_USER), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("deck").content()).contains("deck is unavailable");
        verify(data).ownsDeck(42, USER);
        verify(data, never()).addFlashcard(any(), anyString());
    }

    @Test
    void olderPreviewWithoutEtymologyCanStillBeSaved() throws Exception {
        String draft = "{\"Front\":\"meaning\",\"Back\":\"word\",\"Translations\":{}}";
        when(repository.draft(DISCORD_USER, PREVIEW)).thenReturn(Optional.of(new DiscordRepository.StoredDraft(USER, draft)));
        when(data.ownsDeck(42, USER)).thenReturn(true);
        when(data.addFlashcard(any(), eq(USER))).thenReturn(true);
        dispatch(component("old-draft", "save:" + PREVIEW, List.of("42"), DISCORD_USER), Instant.now())
                .andExpect(status().isOk());
        assertThat(message("old-draft").content()).contains("Card added");
        var card = ArgumentCaptor.forClass(Flashcard.class);
        verify(data).addFlashcard(card.capture(), eq(USER));
        assertThat(card.getValue().getEtymology()).isNull();
    }

    private DiscordBot.Message message(String token) throws Exception {
        var message = ArgumentCaptor.forClass(DiscordBot.Message.class);
        verify(webhook, timeout(3000)).editOriginal(eq(token), message.capture());
        return message.getValue();
    }

    private ResultActions dispatch(String payload, Instant signedAt) throws Exception {
        String timestamp = Long.toString(signedAt.getEpochSecond());
        return mvc.perform(post("/discord/interactions").contentType(APPLICATION_JSON)
                .header("X-Signature-Timestamp", timestamp)
                .header("X-Signature-Ed25519", sign(timestamp, payload)).content(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private String command(String token, String name, List<?> options) {
        return json.writeValueAsString(Map.of("type", 2, "application_id", "1234", "token", token,
                "user", Map.of("id", DISCORD_USER), "data", Map.of("name", name, "options", options)));
    }

    private String component(String token, String customId, List<String> values, String discordId) {
        return json.writeValueAsString(Map.of("type", 3, "application_id", "1234", "token", token,
                "member", Map.of("user", Map.of("id", discordId)),
                "data", Map.of("custom_id", customId, "values", values)));
    }

    private static String sign(String timestamp, String body) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(DISCORD_KEY.getPrivate());
        signer.update(timestamp.getBytes(StandardCharsets.US_ASCII));
        signer.update(body.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(signer.sign());
    }

    private static KeyPair keyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
