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

    public int countByDeckId(int deckId) {
        return db.queryPaginator(byDeck(deckId).select(Select.COUNT).build()).stream()
                .mapToInt(QueryResponse::count).sum();
    }

    public boolean insert(Flashcard card, long userId) {
        var put = TransactWriteItem.builder().put(request -> request.tableName(table)
                .conditionExpression("attribute_not_exists(deckId)").item(FlashcardItem.write(card))).build();
        return writeOwned(card.getDeckId(), userId, put);
    }

    public boolean updateReview(Flashcard card, int nextStage, long reviewedAt, long userId) {
        var update = TransactWriteItem.builder().update(request -> request.tableName(table)
                .key(key(card.getDeckId(), card.getBack()))
                .updateExpression("SET #stage = :next, lastReviewed = :now")
                .conditionExpression("#stage = :old AND lastReviewed = :previous")
                .expressionAttributeNames(Map.of("#stage", "stage"))
                .expressionAttributeValues(Map.of(":old", number(card.getStage()), ":previous", number(card.getLastReviewed()),
                        ":next", number(nextStage), ":now", number(reviewedAt)))).build();
        return writeOwned(card.getDeckId(), userId, update);
    }

    private boolean writeOwned(int deckId, long userId, TransactWriteItem change) {
        var owner = TransactWriteItem.builder().conditionCheck(decks.ownerCondition(deckId, userId)).build();
        try {
            db.transactWriteItems(request -> request.clientRequestToken(UUID.randomUUID().toString())
                    .transactItems(owner, change));
            return true;
        } catch (TransactionCanceledException e) {
            if (failedCondition(e, 1)) {
                return false;
            }
            throw e;
        }
    }

    private static boolean failedCondition(TransactionCanceledException e, int position) {
        return e.cancellationReasons().size() > position
                && "ConditionalCheckFailed".equals(e.cancellationReasons().get(position).code());
    }
}
