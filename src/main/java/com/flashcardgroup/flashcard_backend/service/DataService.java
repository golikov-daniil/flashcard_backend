package com.flashcardgroup.flashcard_backend.service;

import com.flashcardgroup.flashcard_backend.model.Deck;
import com.flashcardgroup.flashcard_backend.model.Flashcard;
import com.flashcardgroup.flashcard_backend.model.User;
import com.flashcardgroup.flashcard_backend.repo.DeckRepository;
import com.flashcardgroup.flashcard_backend.repo.FlashcardRepository;
import com.flashcardgroup.flashcard_backend.repo.UserRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class DataService {
    private final UserRepository users;
    private final DeckRepository decks;
    private final FlashcardRepository cards;
    private final ImageStorageService images;

    public DataService(UserRepository users, DeckRepository decks, FlashcardRepository cards, ImageStorageService images) {
        this.users = users;
        this.decks = decks;
        this.cards = cards;
        this.images = images;
    }

    public UserRepository.Registration register(String username, String email, String passwordHash) {
        return users.register(username, email, passwordHash);
    }

    public Optional<User> getUserByUsername(String username) {
        return users.findByUsername(username);
    }

    public List<Deck> getDecksByUserId(String userId) {
        return decks.findByUserId(userId);
    }

    public Deck createDeck(String userId, String name, String description) {
        return decks.create(userId, name, description);
    }

    public boolean deleteDeck(int deckId, String userId) {
        String token = decks.beginDelete(deckId, userId);
        if (token == null) return false;
        cards.deleteForDeck(deckId, userId, token, images::deleteImage);
        decks.finishDelete(deckId, userId, token);
        return true;
    }

    public boolean ownsDeck(int deckId, String userId) {
        return decks.ownedBy(deckId, userId);
    }

    public FlashcardRepository.DeleteResult deleteCard(int deckId, String back, String userId) {
        if (!ownsDeck(deckId, userId)) return FlashcardRepository.DeleteResult.NOT_FOUND;
        return cards.deleteCard(deckId, back, userId, images::deleteImage);
    }

    public boolean addFlashcard(Flashcard card, String userId) {
        return cards.insert(card, userId);
    }

    public List<Flashcard> getAllCards(int deckId, String userId) {
        return ownsDeck(deckId, userId) ? cards.findByDeckId(deckId) : List.of();
    }

    public List<Flashcard> getReviewableCards(int deckId, String userId) {
        return getAllCards(deckId, userId).stream().filter(Flashcard::shouldReview).toList();
    }

    public Optional<Flashcard> getFlashcard(int deckId, String back, String userId) {
        return ownsDeck(deckId, userId) ? cards.findByKey(deckId, back) : Optional.empty();
    }

    public boolean updateFlashcardReview(Flashcard card, int nextStage, long reviewedAt, String userId) {
        return cards.updateReview(card, nextStage, reviewedAt, userId);
    }
}
