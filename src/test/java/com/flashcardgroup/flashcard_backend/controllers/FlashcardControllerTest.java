package com.flashcardgroup.flashcard_backend.controllers;

import tools.jackson.databind.ObjectMapper;
import com.flashcardgroup.flashcard_backend.model.Flashcard;
import com.flashcardgroup.flashcard_backend.model.Deck;
import com.flashcardgroup.flashcard_backend.model.User;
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

    private final Authentication owner = new UsernamePasswordAuthenticationToken(1L, null);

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

    private User createMockUser(Integer userId, String username) {
        User user = new User();
        user.setUserId(userId);
        user.setUsername(username);
        return user;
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

        when(dataService.getReviewableCards(deckId, 1L)).thenReturn(mockCards);

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(2));
                // Rely on DTO mapping correctness; field names are validated elsewhere

        verify(dataService, times(1)).getReviewableCards(deckId, 1L);
    }

    @Test
    @DisplayName("GET /reviewable-cards/{deckId} returns empty list when no reviewable cards")
    void getReviewableCards_emptyList() throws Exception {
        Integer deckId = 1;
        when(dataService.getReviewableCards(deckId, 1L)).thenReturn(Collections.emptyList());

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));

        verify(dataService, times(1)).getReviewableCards(deckId, 1L);
    }

    @Test
    @DisplayName("GET /reviewable-cards/{deckId} handles service exception")
    void getReviewableCards_serviceException() throws Exception {
        Integer deckId = 1;
        when(dataService.getReviewableCards(deckId, 1L)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(get("/reviewable-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getReviewableCards(deckId, 1L);
    }

    @ParameterizedTest
    @CsvSource({"3,true,4", "3,false,2", "6,true,6", "1,false,1"})
    void updateCardUsesBoundedStageAndUnixSeconds(int stage, boolean remembered, int expected) throws Exception {
        Flashcard card = createMockFlashcard(1, "Hello", "Bonjour", stage);
        long before = Instant.now().getEpochSecond();
        when(dataService.getFlashcard(1, "Bonjour", 1L)).thenReturn(Optional.of(card));
        when(dataService.updateFlashcardReview(eq(card), eq(expected), anyLong(), eq(1L))).thenReturn(true);

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", remembered))))
                .andExpect(status().isOk())
                .andExpect(content().string("Flashcard updated successfully."));

        long after = Instant.now().getEpochSecond();
        verify(dataService).updateFlashcardReview(eq(card), eq(expected),
                longThat(time -> time >= before && time <= after), eq(1L));
    }

    @Test
    void existingCardWithImageIsRejectedBeforeUpload() throws Exception {
        when(dataService.ownsDeck(1, 1L)).thenReturn(true);
        when(dataService.getFlashcard(1, "Schön", 1L))
                .thenReturn(Optional.of(createMockFlashcard(1, "Beautiful", "Schön", 2)));
        mockMvc.perform(multipart("/flashcards")
                        .file(new MockMultipartFile("image", "test.png", "image/png", new byte[]{1}))
                        .param("DeckID", "1").param("Front", "Beautiful").param("Back", "Schön")
                        .principal(owner))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(imageStorageService);
        verify(dataService, never()).addFlashcard(any(), anyLong());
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

        when(dataService.ownsDeck(1, 1L)).thenReturn(true);
        when(dataService.addFlashcard(any(), eq(1L))).thenReturn(true);
        mockMvc.perform(multipart("/flashcards").principal(owner)
                        .param("DeckID", "1").param("Front", "Word").param("Back", valid))
                .andExpect(status().isCreated());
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
        when(dataService.getFlashcard(1, "Bonjour", 1L)).thenReturn(Optional.of(card));
        when(dataService.updateFlashcardReview(eq(card), eq(4), anyLong(), eq(1L))).thenReturn(false);
        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true))))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("POST /update-card returns 404 when flashcard not found")
    void updateCard_flashcardNotFound() throws Exception {
        var payload = Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true);

        when(dataService.getFlashcard(1, "Bonjour", 1L)).thenReturn(Optional.empty());

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Flashcard not found."));

        verify(dataService, times(1)).getFlashcard(1, "Bonjour", 1L);
        verify(dataService, never()).updateFlashcardReview(any(), anyInt(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("POST /update-card handles service exception")
    void updateCard_serviceException() throws Exception {
        var payload = Map.of("DeckID", 1, "Back", "Bonjour", "Remembered", true);

        when(dataService.getFlashcard(1, "Bonjour", 1L)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(post("/update-card").principal(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getFlashcard(1, "Bonjour", 1L);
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

        when(dataService.getAllCards(deckId, 1L)).thenReturn(mockCards);

        mockMvc.perform(get("/all-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].DeckID").value(1))
                .andExpect(jsonPath("$[0].Back").value("Bonjour"))
                .andExpect(jsonPath("$[0].CardID").doesNotHaveJsonPath());

        verify(dataService, times(1)).getAllCards(deckId, 1L);
    }

    @Test
    @DisplayName("GET /all-cards/{deckId} handles service exception")
    void getAllCards_serviceException() throws Exception {
        Integer deckId = 1;
        when(dataService.getAllCards(deckId, 1L)).thenThrow(SdkClientException.create("Database error"));

        mockMvc.perform(get("/all-cards/{deckId}", deckId).principal(owner))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getAllCards(deckId, 1L);
    }

    // Tests for user-decks endpoint using Authentication principal
    @Test
    @DisplayName("GET /user-decks returns user decks successfully")
    void getUserDecks_success() throws Exception {
        Long userId = 1L;
        List<Deck> mockDecks = Arrays.asList(
                new Deck(1, 1, "Deck 1", "Description 1", 7),
                new Deck(2, 1, "Deck 2", "Description 2", 0)
        );

        when(dataService.getDecksByUserId(userId.intValue())).thenReturn(mockDecks);

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/user-decks").principal(authentication))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].CardCount").value(7))
                .andExpect(jsonPath("$[1].CardCount").value(0));

        verify(dataService, times(1)).getDecksByUserId(userId.intValue());
    }

    @Test
    @DisplayName("GET /user-decks returns empty list when no decks found")
    void getUserDecks_emptyList() throws Exception {
        Long userId = 1L;

        when(dataService.getDecksByUserId(userId.intValue())).thenReturn(Collections.emptyList());

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/user-decks").principal(authentication))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));

        verify(dataService, times(1)).getDecksByUserId(userId.intValue());
    }

    @Test
    @DisplayName("GET /user-decks handles service exception")
    void getUserDecks_serviceException() throws Exception {
        Long userId = 1L;

        when(dataService.getDecksByUserId(userId.intValue())).thenThrow(SdkClientException.create("Database error"));

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/user-decks").principal(authentication))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getDecksByUserId(userId.intValue());
    }

    // Tests for get-username endpoint using Authentication principal
    @Test
    @DisplayName("GET /get-username returns username successfully")
    void getUsername_success() throws Exception {
        Long userId = 1L;
        User mockUser = createMockUser(userId.intValue(), "john_doe");

        when(dataService.getUserById(userId)).thenReturn(Optional.of(mockUser));

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/get-username").principal(authentication))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.userId").value(userId.intValue()))
                .andExpect(jsonPath("$.username").value("john_doe"));

        verify(dataService, times(1)).getUserById(userId);
    }

    @Test
    @DisplayName("GET /get-username returns 404 when user not found")
    void getUsername_userNotFound() throws Exception {
        Long userId = 1L;

        when(dataService.getUserById(userId)).thenReturn(Optional.empty());

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/get-username").principal(authentication))
                .andExpect(status().isNotFound())
                .andExpect(content().string("User not found."));

        verify(dataService, times(1)).getUserById(userId);
    }

    @Test
    @DisplayName("GET /get-username handles service exception")
    void getUsername_serviceException() throws Exception {
        Long userId = 1L;

        when(dataService.getUserById(userId)).thenThrow(SdkClientException.create("Database error"));

        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(userId);

        mockMvc.perform(get("/get-username").principal(authentication))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Storage request failed"));

        verify(dataService, times(1)).getUserById(userId);
    }
}
