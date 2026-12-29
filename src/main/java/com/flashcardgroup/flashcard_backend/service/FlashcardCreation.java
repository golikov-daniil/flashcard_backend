package com.flashcardgroup.flashcard_backend.service;

import com.flashcardgroup.flashcard_backend.model.Flashcard;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

public final class FlashcardCreation {
    public static final String BACK_TOO_LONG = "Back must be at most 1024 UTF-8 bytes.";

    private FlashcardCreation() {}

    public static String validationError(Integer deckId, String front, String back) {
        if (deckId == null || front == null || front.isBlank() || back == null || back.isBlank()) {
            return "DeckID, Front and Back are required.";
        }
        return backTooLong(back) ? BACK_TOO_LONG : null;
    }

    public static boolean backTooLong(String back) {
        return back.getBytes(StandardCharsets.UTF_8).length > 1024;
    }

    public static Flashcard newCard(int deckId, String front, String back) {
        var card = new Flashcard();
        card.setDeckId(deckId);
        card.setFront(front);
        card.setBack(back);
        card.setStage(1);
        card.setLastReviewed(Instant.now().getEpochSecond());
        return card;
    }
}
