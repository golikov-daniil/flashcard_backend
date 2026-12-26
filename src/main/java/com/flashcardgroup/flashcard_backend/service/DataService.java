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

    public DataService(UserRepository users, DeckRepository decks, FlashcardRepository cards) {
        this.users = users;
        this.decks = decks;
        this.cards = cards;
    }

    public UserRepository.Registration register(String username, String email, String passwordHash) {
        return users.register(username, email, passwordHash);
    }

    public Optional<User> getUserByUsername(String username) {
        return users.findByUsername(username);
    }

    public Optional<User> getUserById(long userId) {
        return users.findById(userId);
    }

    public List<Deck> getDecksByUserId(int userId) {
        return decks.findByUserId(userId).stream()
                .map(deck -> new Deck(deck.deckId(), deck.userId(), deck.name(), deck.description(),
                        cards.countByDeckId(deck.deckId())))
                .toList();
    }

    public boolean ownsDeck(int deckId, long userId) {
        return decks.ownedBy(deckId, userId);
    }

    public boolean addFlashcard(Flashcard card, long userId) {
        return cards.insert(card, userId);
    }

    public List<Flashcard> getAllCards(int deckId, long userId) {
        return ownsDeck(deckId, userId) ? cards.findByDeckId(deckId) : List.of();
    }

    public List<Flashcard> getReviewableCards(int deckId, long userId) {
        return getAllCards(deckId, userId).stream().filter(Flashcard::shouldReview).toList();
    }

    public Optional<Flashcard> getFlashcard(int deckId, String back, long userId) {
        return ownsDeck(deckId, userId) ? cards.findByKey(deckId, back) : Optional.empty();
    }

    public boolean updateFlashcardReview(Flashcard card, int nextStage, long reviewedAt, long userId) {
        return cards.updateReview(card, nextStage, reviewedAt, userId);
    }
}
