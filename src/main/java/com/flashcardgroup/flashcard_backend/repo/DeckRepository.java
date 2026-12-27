package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Deck;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.number;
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

    private static Map<String, AttributeValue> key(int deckId) {
        return Map.of("deckId", text(Integer.toString(deckId)));
    }

    public boolean ownedBy(int deckId, String userId) {
        var deck = db.getItem(request -> request.tableName(table).consistentRead(true)
                .key(key(deckId)).projectionExpression("userId"));
        return text(userId).equals(deck.item().get("userId"));
    }

    TransactWriteItem checkOwner(int deckId, String userId) {
        return TransactWriteItem.builder().conditionCheck(check -> check.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner")
                .expressionAttributeValues(Map.of(":owner", text(userId)))).build();
    }

    // DynamoDB allows only one action per item, so the increment also checks ownership.
    TransactWriteItem incrementCardCount(int deckId, String userId) {
        return TransactWriteItem.builder().update(update -> update.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND attribute_exists(cardCount)")
                .updateExpression("ADD cardCount :one")
                .expressionAttributeValues(Map.of(":owner", text(userId), ":one", number(1)))).build();
    }

    public List<Deck> findByUserId(String userId) {
        var request = ScanRequest.builder().tableName(table).consistentRead(true)
                .filterExpression("userId = :owner")
                .expressionAttributeValues(Map.of(":owner", text(userId))).build();
        return db.scanPaginator(request).items().stream()
                .map(item -> new Deck(Integer.valueOf(item.get("deckId").s()), userId,
                        item.get("name").s(), optionalText(item, "description"),
                        Integer.parseInt(Objects.requireNonNull(item.get("cardCount"),
                                "Deck cardCount is required").n())))
                .sorted(Comparator.comparingInt(Deck::deckId)).toList();
    }
}
