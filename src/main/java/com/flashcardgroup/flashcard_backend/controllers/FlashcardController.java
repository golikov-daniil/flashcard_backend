package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.DeckDTO;
import com.flashcardgroup.flashcard_backend.dto.FlashcardDTO;
import com.flashcardgroup.flashcard_backend.dto.FlashcardForm;
import com.flashcardgroup.flashcard_backend.security.SignedInUser;
import com.flashcardgroup.flashcard_backend.service.DataService;
import com.flashcardgroup.flashcard_backend.service.FlashcardCreation;
import com.flashcardgroup.flashcard_backend.service.ImageStorageService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.flashcardgroup.flashcard_backend.service.FlashcardCreation.BACK_TOO_LONG;

@RestController
@CrossOrigin
public class FlashcardController {
    private static final String DUPLICATE_CARD = "Flashcard with the same back already exists in this deck.";

    private final DataService dataService;
    private final ImageStorageService imageStorageService;
    private final ObjectMapper objectMapper;

    public FlashcardController(DataService dataService, ImageStorageService imageStorageService, ObjectMapper objectMapper) {
        this.dataService = dataService;
        this.imageStorageService = imageStorageService;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/flashcards", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> addFlashcard(@ModelAttribute FlashcardForm form, Authentication auth) throws IOException {
        String userId = auth.getName();
        String validationError = FlashcardCreation.validationError(form.DeckID(), form.Front(), form.Back());
        if (validationError != null) {
            return ResponseEntity.badRequest().body(validationError);
        }
        if (!dataService.ownsDeck(form.DeckID(), userId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Deck not found");
        }

        var card = FlashcardCreation.newCard(form.DeckID(), form.Front(), form.Back());
        card.setMetadata(form.Metadata());
        card.setExample(form.Example());
        card.setOccurrenceIndices(form.OccurrenceIndices());
        card.setSynonyms(form.Synonyms());
        card.setPartOfSpeech(form.PartOfSpeech());
        card.setClassifiers(form.Classifiers());
        card.setEtymology(form.Etymology());

        if (form.Translations() != null && !form.Translations().isBlank()) {
            try {
                card.setTranslations(objectMapper.readValue(form.Translations(),
                        new TypeReference<Map<String, String>>() {}));
            } catch (tools.jackson.core.JacksonException e) {
                return ResponseEntity.badRequest().body("Invalid Translations JSON: " + e.getMessage());
            }
        }

        MultipartFile image = form.image();
        if (image != null && !image.isEmpty()) {
            // Avoid uploading an image for an existing card. The write still checks for races.
            if (dataService.getFlashcard(form.DeckID(), form.Back(), userId).isPresent()) {
                return ResponseEntity.badRequest().body(DUPLICATE_CARD);
            }
            try (var input = image.getInputStream()) {
                card.setImageNo(imageStorageService.uploadImage("flashcards/" + form.DeckID(),
                        image.getOriginalFilename(), image.getContentType(), input, image.getSize()));
            }
        }

        if (!dataService.addFlashcard(card, userId)) {
            return ResponseEntity.badRequest().body(DUPLICATE_CARD);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body("Flashcard added successfully.");
    }

    public record DeleteCardRequest(Integer DeckID, String Back) {}

    @DeleteMapping("/flashcards")
    public ResponseEntity<?> deleteCard(@RequestBody DeleteCardRequest request, Authentication auth) {
        if (request.DeckID() == null || request.Back() == null || request.Back().isBlank()) {
            return ResponseEntity.badRequest().body("DeckID and Back are required.");
        }
        if (FlashcardCreation.backTooLong(request.Back())) {
            return ResponseEntity.badRequest().body(BACK_TOO_LONG);
        }
        return switch (dataService.deleteCard(request.DeckID(), request.Back(), auth.getName())) {
            case DELETED -> ResponseEntity.noContent().build();
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT).body("Card changed. Refresh and retry.");
        };
    }

    @GetMapping("/reviewable-cards/{deckId}")
    public List<FlashcardDTO> getReviewableCards(@PathVariable Integer deckId, Authentication auth) {
        return dataService.getReviewableCards(deckId, auth.getName()).stream()
                .map(FlashcardDTO::fromEntity).toList();
    }

    public record ReviewRequest(Integer DeckID, String Back, Boolean Remembered) {}

    @PostMapping("/update-card")
    public ResponseEntity<String> updateCard(@RequestBody ReviewRequest review, Authentication auth) {
        if (review.DeckID() == null || review.Back() == null || review.Back().isBlank()
                || review.Remembered() == null) {
            return ResponseEntity.badRequest().body("DeckID, Back and Remembered are required.");
        }
        if (FlashcardCreation.backTooLong(review.Back())) {
            return ResponseEntity.badRequest().body(BACK_TOO_LONG);
        }
        String userId = auth.getName();
        var result = dataService.getFlashcard(review.DeckID(), review.Back(), userId);
        if (result.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Flashcard not found.");
        }

        var card = result.get();
        int nextStage = Math.clamp(card.getStage() + (review.Remembered() ? 1 : -1), 1, 6);
        if (!dataService.updateFlashcardReview(card, nextStage, Instant.now().getEpochSecond(), userId)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Flashcard changed. Refresh and retry.");
        }
        return ResponseEntity.ok("Flashcard updated successfully.");
    }

    @GetMapping("/all-cards/{deckId}")
    public List<FlashcardDTO> getAllCards(@PathVariable Integer deckId, Authentication auth) {
        return dataService.getAllCards(deckId, auth.getName()).stream()
                .map(FlashcardDTO::fromEntity).toList();
    }

    @GetMapping("/user-decks")
    public List<DeckDTO> getUserDecks(Authentication auth) {
        return dataService.getDecksByUserId(auth.getName()).stream()
                .map(DeckDTO::fromEntity).toList();
    }

    public record CreateDeckRequest(String Name, String Description) {}

    @PostMapping("/decks")
    public ResponseEntity<?> createDeck(@RequestBody CreateDeckRequest request, Authentication auth) {
        if (request.Name() == null || request.Name().isBlank()) {
            return ResponseEntity.badRequest().body("Name is required.");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(DeckDTO.fromEntity(
                dataService.createDeck(auth.getName(), request.Name().trim(), request.Description())));
    }

    @DeleteMapping("/decks/{deckId}")
    public ResponseEntity<?> deleteDeck(@PathVariable int deckId, Authentication auth) {
        return dataService.deleteDeck(deckId, auth.getName())
                ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @GetMapping("/get-username")
    public Map<String, String> getUsername(@AuthenticationPrincipal SignedInUser user) {
        return Map.of("userId", user.userId(), "username", user.username());
    }
}
