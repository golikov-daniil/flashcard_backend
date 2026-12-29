package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Flashcard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.*;

@Repository
public class FlashcardRepository {
    private final DynamoDbClient db;
    private final DeckRepository decks;
    private final String table;

    public FlashcardRepository(DynamoDbClient db, DeckRepository decks,
                               @Value("${aws.dynamodb.cards-table}") String table) {
        this.db = db;
        this.decks = decks;
        this.table = table;
    }

    private static Map<String, AttributeValue> key(int deckId, String back) {
        return Map.of("deckId", number(deckId), "back", text(back));
    }

    public Optional<Flashcard> findByKey(int deckId, String back) {
        var result = db.getItem(request -> request.tableName(table).consistentRead(true)
                .key(key(deckId, back)));
        return result.hasItem() ? Optional.of(FlashcardItem.read(result.item())) : Optional.empty();
    }

    private QueryRequest.Builder byDeck(int deckId) {
        return QueryRequest.builder().tableName(table).consistentRead(true)
                .keyConditionExpression("deckId = :deck")
                .expressionAttributeValues(Map.of(":deck", number(deckId)));
    }

    public List<Flashcard> findByDeckId(int deckId) {
        return db.queryPaginator(byDeck(deckId).build()).items().stream()
                .map(FlashcardItem::read).toList();
    }

    public void deleteForDeck(int deckId, String userId, String token, Consumer<String> deleteImage) {
        // Each delete checks the lock in the same transaction. A retry can resume safely.
        var request = byDeck(deckId).projectionExpression("deckId, #back, imageNo")
                .expressionAttributeNames(Map.of("#back", "back")).build();
        for (var item : db.queryPaginator(request).items()) {
            var image = item.get("imageNo");
            if (image != null && image.s() != null && !image.s().isBlank()) {
                // Keep the card until its image has been deleted so a failed request can be retried.
                deleteImage.accept(image.s());
            }
            var delete = TransactWriteItem.builder().delete(d -> d.tableName(table)
                    .key(key(deckId, item.get("back").s()))).build();
            db.transactWriteItems(write -> write.transactItems(decks.checkDeleting(deckId, userId, token), delete));
        }
    }

    public boolean insert(Flashcard card, String userId) {
        var put = TransactWriteItem.builder().put(request -> request.tableName(table)
                .conditionExpression("attribute_not_exists(deckId)").item(FlashcardItem.write(card))).build();
        return writeOwned(decks.incrementCardCount(card.getDeckId(), userId), put);
    }

    public boolean updateReview(Flashcard card, int nextStage, long reviewedAt, String userId) {
        var update = TransactWriteItem.builder().update(request -> request.tableName(table)
                .key(key(card.getDeckId(), card.getBack()))
                .updateExpression("SET #stage = :next, lastReviewed = :now")
                .conditionExpression("#stage = :old AND lastReviewed = :previous")
                .expressionAttributeNames(Map.of("#stage", "stage"))
                .expressionAttributeValues(Map.of(":old", number(card.getStage()), ":previous", number(card.getLastReviewed()),
                        ":next", number(nextStage), ":now", number(reviewedAt)))).build();
        return writeOwned(decks.checkOwner(card.getDeckId(), userId), update);
    }

    private boolean writeOwned(TransactWriteItem deckAction, TransactWriteItem cardAction) {
        try {
            db.transactWriteItems(request -> request.clientRequestToken(UUID.randomUUID().toString())
                    .transactItems(deckAction, cardAction));
            return true;
        } catch (TransactionCanceledException e) {
            if (failedCondition(e, 1)) {
                return false;
            }
            throw e;
        }
    }
}
