package com.flashcardgroup.flashcard_backend.model;

public record Deck(Integer deckId, String userId, String name, String description, int cardCount) {}
