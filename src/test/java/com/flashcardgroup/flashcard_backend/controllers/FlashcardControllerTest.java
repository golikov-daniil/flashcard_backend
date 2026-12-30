package com.flashcardgroup.flashcard_backend.controllers;

import tools.jackson.databind.ObjectMapper;
import com.flashcardgroup.flashcard_backend.model.Flashcard;
import com.flashcardgroup.flashcard_backend.model.Deck;
import com.flashcardgroup.flashcard_backend.service.DataService;
import com.flashcardgroup.flashcard_backend.service.ImageStorageService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(FlashcardController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class FlashcardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DataService dataService;

    // Required for controller instantiation even though not used in these tests
    // (FlashcardController constructor requires it)
    @MockitoBean
    private ImageStorageService imageStorageService;

    @Autowired
    private ObjectMapper objectMapper;

    private static final String USER_ID = "33a3fe52-5397-4d31-985e-bf09d1d099fc";
    private final Authentication owner = new UsernamePasswordAuthenticationToken(USER_ID, null);

    // Test data setup methods
    private Flashcard createMockFlashcard(Integer deckId, String front, String back, Integer stage) {
        Flashcard flashcard = new Flashcard();
        flashcard.setFront(front);
        flashcard.setBack(back);
        flashcard.setStage(stage);
        flashcard.setLastReviewed(System.currentTimeMillis() / 1000);

        flashcard.setDeckId(deckId);
        return flashcard;
    }

    // Tests for getReviewableCards endpoint
    @Test
    @DisplayName("GET /reviewable-cards/{deckId} returns reviewable cards successfully")
    void getReviewableCards_success() throws Exception {
        Integer deckId = 1;
        List<Flashcard> mockCards = Arrays.asList(
                createMockFlashcard(deckId, "Hello", "Bonjour", 2),
                createMockFlashcard(deckId, "Goodbye", "Au revoir", 1)
        );

        when(dataService.getReviewableCards(deckId, USER_ID)).thenReturn(mockCards);

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(2));
                // Rely on DTO mapping correctness; field names are validated elsewhere

        verify(dataService, times(1)).getReviewableCards(deckId, USER_ID);
    }

    @Test
    @DisplayName("GET /reviewable-cards/{deckId} returns empty list when no reviewable cards")
    void getReviewableCards_emptyList() throws Exception {
        Integer deckId = 1;
        when(dataService.getReviewableCards(deckId, USER_ID)).thenReturn(Collections.emptyList());

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));

        verify(dataService, times(1)).getReviewableCards(deckId, USER_ID);
    }

    @Test
    @DisplayName("GET /reviewable-cards/{deckId} handles service exception")
    void getReviewableCards_serviceException() throws Exception {
        Integer deckId = 1;
        when(dataService.getReviewableCards(deckId, USER_ID)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getReviewableCards(deckId, USER_ID);
    }

    @ParameterizedTest
    @CsvSource({"3,true,4", "3,false,2", "6,true,6", "1,false,1"})
    void updateCardUsesBoundedStageAndUnixSeconds(int stage, boolean remembered, int expected) throws Exception {
        Flashcard card = createMockFlashcard(1, "Hello", "Bonjour", stage);
        long before = Instant.now().getEpochSecond();
        when(dataService.getFlashcard(1, "Bonjour", USER_ID)).thenReturn(Optional.of(card));
        when(dataService.updateFlashcardReview(eq(card), eq(expected), anyLong(), eq(USER_ID))).thenReturn(true);

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", remembered))))
                .andExpect(status().isOk())
                .andExpect(content().string("Flashcard updated successfully."));

        long after = Instant.now().getEpochSecond();
        verify(dataService).updateFlashcardReview(eq(card), eq(expected),
                longThat(time -> time >= before && time <= after), eq(USER_ID));
    }

    @Test
    void existingCardWithImageIsRejectedBeforeUpload() throws Exception {
        when(dataService.ownsDeck(1, USER_ID)).thenReturn(true);
        when(dataService.getFlashcard(1, "Schön", USER_ID))
                .thenReturn(Optional.of(createMockFlashcard(1, "Beautiful", "Schön", 2)));
        mockMvc.perform(multipart("/flashcards")
                        .file(new MockMultipartFile("image", "test.png", "image/png", new byte[]{1}))
                        .param("DeckID", "1").param("Front", "Beautiful").param("Back", "Schön")
                        .principal(owner))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(imageStorageService);
        verify(dataService, never()).addFlashcard(any(), anyString());
    }

    @Test
    void sortKeyLimitCountsUtf8BytesOnBothCreateAndReview() throws Exception {
        String valid = "ü".repeat(512);
        String tooLong = valid + "x";
        mockMvc.perform(multipart("/flashcards").principal(owner)
                        .param("DeckID", "1").param("Front", "Word").param("Back", tooLong))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/update-card").principal(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("DeckID", 1, "Back", tooLong, "Remembered", false))))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(dataService);

        when(dataService.ownsDeck(1, USER_ID)).thenReturn(true);
        when(dataService.addFlashcard(any(), eq(USER_ID))).thenReturn(true);
        mockMvc.perform(multipart("/flashcards").principal(owner)
                        .param("DeckID", "1").param("Front", "Word").param("Back", valid))
                .andExpect(status().isCreated());
    }

    @Test
    void etymologyIsAcceptedOnCreationAndReturnedForSavedCards() throws Exception {
        when(dataService.ownsDeck(1, USER_ID)).thenReturn(true);
        when(dataService.addFlashcard(any(), eq(USER_ID))).thenReturn(true);
        mockMvc.perform(multipart("/flashcards").principal(owner)
                        .param("DeckID", "1").param("Front", "river edge").param("Back", "bank")
                        .param("Etymology", "From Old Norse banki"))
                .andExpect(status().isCreated());
        var card = org.mockito.ArgumentCaptor.forClass(Flashcard.class);
        verify(dataService).addFlashcard(card.capture(), eq(USER_ID));
        org.assertj.core.api.Assertions.assertThat(card.getValue().getEtymology()).isEqualTo("From Old Norse banki");
        when(dataService.getAllCards(1, USER_ID)).thenReturn(List.of(card.getValue(), createMockFlashcard(1, "old", "old", 1)));
        mockMvc.perform(get("/all-cards/1").principal(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].Etymology").value("From Old Norse banki"))
                .andExpect(jsonPath("$[1].Etymology").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"DeckID\":1,\"Back\":\"apple\"}",
            "{\"DeckID\":1,\"Remembered\":false}",
            "{\"Back\":\"apple\",\"Remembered\":true}",
            "{\"DeckID\":1,\"Back\":\"  \",\"Remembered\":true}"
    })
    void reviewRequiresAResultAndCompleteKey(String payload) throws Exception {
        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(dataService);
    }

    @Test
    void updateCardRejectsAStaleReview() throws Exception {
        Flashcard card = createMockFlashcard(1, "Hello", "Bonjour", 3);
        when(dataService.getFlashcard(1, "Bonjour", USER_ID)).thenReturn(Optional.of(card));
        when(dataService.updateFlashcardReview(eq(card), eq(4), anyLong(), eq(USER_ID))).thenReturn(false);
        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true))))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("POST /update-card returns 404 when flashcard not found")
    void updateCard_flashcardNotFound() throws Exception {
        var payload = Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true);

        when(dataService.getFlashcard(1, "Bonjour", USER_ID)).thenReturn(Optional.empty());

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Flashcard not found."));

        verify(dataService, times(1)).getFlashcard(1, "Bonjour", USER_ID);
        verify(dataService, never()).updateFlashcardReview(any(), anyInt(), anyLong(), anyString());
    }

    @Test
    @DisplayName("POST /update-card handles service exception")
    void updateCard_serviceException() throws Exception {
        var payload = Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true);

        when(dataService.getFlashcard(1, "Bonjour", USER_ID)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getFlashcard(1, "Bonjour", USER_ID);
    }

    // Tests for getAllCards endpoint
    @Test
    @DisplayName("GET /all-cards/{deckId} returns all cards successfully")
    void getAllCards_success() throws Exception {
        Integer deckId = 1;
        List<Flashcard> mockCards = Arrays.asList(
                createMockFlashcard(deckId, "Hello", "Bonjour", 2),
                createMockFlashcard(deckId, "Goodbye", "Au revoir", 1),
                createMockFlashcard(deckId, "Thank you", "Merci", 3)
        );

        when(dataService.getAllCards(deckId, USER_ID)).thenReturn(mockCards);

        mockMvc.perform(get("/all-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].DeckID").value(1))
                .andExpect(jsonPath("$[0].Back").value("Bonjour"));

        verify(dataService, times(1)).getAllCards(deckId, USER_ID);
    }

    @Test
    @DisplayName("GET /all-cards/{deckId} handles service exception")
    void getAllCards_serviceException() throws Exception {
        Integer deckId = 1;
        when(dataService.getAllCards(deckId, USER_ID)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(get("/all-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getAllCards(deckId, USER_ID);
    }

    // Tests for user-decks endpoint using Authentication principal
    @Test
    @DisplayName("GET /user-decks returns user decks successfully")
    void getUserDecks_success() throws Exception {
        List<Deck> mockDecks = Arrays.asList(
                new Deck(1, USER_ID, "Deck 1", "Description 1", 7),
                new Deck(2, USER_ID, "Deck 2", "Description 2", 0)
        );

        when(dataService.getDecksByUserId(USER_ID)).thenReturn(mockDecks);

        mockMvc.perform(get("/user-decks").principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].CardCount").value(7))
                .andExpect(jsonPath("$[1].CardCount").value(0));

        verify(dataService, times(1)).getDecksByUserId(USER_ID);
    }

    @Test
    @DisplayName("GET /user-decks returns empty list when no decks found")
    void getUserDecks_emptyList() throws Exception {
        when(dataService.getDecksByUserId(USER_ID)).thenReturn(Collections.emptyList());

        mockMvc.perform(get("/user-decks").principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));

        verify(dataService, times(1)).getDecksByUserId(USER_ID);
    }

    @Test
    @DisplayName("GET /user-decks handles service exception")
    void getUserDecks_serviceException() throws Exception {
        when(dataService.getDecksByUserId(USER_ID)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(get("/user-decks").principal(owner))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getDecksByUserId(USER_ID);
    }
}
