package com.flashcardgroup.flashcard_backend.model;

public record Deck(Integer deckId, Integer userId, String name, String description, int cardCount) {}
