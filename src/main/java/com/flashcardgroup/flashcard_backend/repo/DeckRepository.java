package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Deck;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.optionalText;
import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.text;

@Repository
public class DeckRepository {
    private final DynamoDbClient db;
    private final String table;

    public DeckRepository(DynamoDbClient db, @Value("${aws.dynamodb.decks-table}") String table) {
        this.db = db;
        this.table = table;
    }

    public boolean ownedBy(int deckId, long userId) {
        var deck = db.getItem(request -> request.tableName(table).consistentRead(true)
                .key(Map.of("deckId", text(Integer.toString(deckId)))).projectionExpression("userId"));
        return text(Long.toString(userId)).equals(deck.item().get("userId"));
    }

    // Verify ownership again in the same transaction as any card write.
    ConditionCheck ownerCondition(int deckId, long userId) {
        return ConditionCheck.builder().tableName(table)
                .key(Map.of("deckId", text(Integer.toString(deckId))))
                .conditionExpression("userId = :owner")
                .expressionAttributeValues(Map.of(":owner", text(Long.toString(userId)))).build();
    }

    public List<Deck> findByUserId(int userId) {
        var request = ScanRequest.builder().tableName(table).consistentRead(true)
                .filterExpression("userId = :owner")
                .expressionAttributeValues(Map.of(":owner", text(Integer.toString(userId)))).build();
        return db.scanPaginator(request).items().stream()
                .map(item -> new Deck(Integer.valueOf(item.get("deckId").s()), userId,
                        item.get("name").s(), optionalText(item, "description"), 0))
                .sorted(Comparator.comparingInt(Deck::deckId)).toList();
    }
}
