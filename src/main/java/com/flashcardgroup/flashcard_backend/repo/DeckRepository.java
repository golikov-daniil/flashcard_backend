package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Deck;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

import java.util.Comparator;
import java.util.HashMap;
import java.util.UUID;
import java.security.SecureRandom;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.number;
import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.optionalText;
import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.text;

@Repository
public class DeckRepository {
    private static final SecureRandom RANDOM = new SecureRandom();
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
                .key(key(deckId)).projectionExpression("userId, deleting"));
        return text(userId).equals(deck.item().get("userId")) && !deck.item().containsKey("deleting");
    }

    TransactWriteItem checkOwner(int deckId, String userId) {
        return TransactWriteItem.builder().conditionCheck(check -> check.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND attribute_not_exists(deleting)")
                .expressionAttributeValues(Map.of(":owner", text(userId)))).build();
    }

    // DynamoDB allows only one action per item, so the increment also checks ownership.
    TransactWriteItem incrementCardCount(int deckId, String userId) {
        return TransactWriteItem.builder().update(update -> update.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND attribute_exists(cardCount) AND attribute_not_exists(deleting)")
                .updateExpression("ADD cardCount :one")
                .expressionAttributeValues(Map.of(":owner", text(userId), ":one", number(1)))).build();
    }

    TransactWriteItem decrementCardCount(int deckId, String userId) {
        return TransactWriteItem.builder().update(update -> update.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND cardCount > :zero AND attribute_not_exists(deleting)")
                .updateExpression("ADD cardCount :minusOne")
                .expressionAttributeValues(Map.of(":owner", text(userId), ":zero", number(0),
                        ":minusOne", number(-1)))).build();
    }

    public Deck create(String userId, String name, String description) {
        for (int attempt = 0; attempt < 20; attempt++) {
            int id = RANDOM.nextInt(Integer.MAX_VALUE) + 1;
            var item = new HashMap<String, AttributeValue>();
            item.put("deckId", text(Integer.toString(id)));
            item.put("userId", text(userId));
            item.put("name", text(name));
            item.put("cardCount", number(0));
            if (description != null) item.put("description", text(description));
            try {
                db.putItem(request -> request.tableName(table).item(item)
                        .conditionExpression("attribute_not_exists(deckId)"));
                return new Deck(id, userId, name, description, 0);
            } catch (ConditionalCheckFailedException ignored) {
                // A generated ID is already in use; try another.
            }
        }
        throw new IllegalStateException("Could not allocate a deck ID");
    }

    public String beginDelete(int deckId, String userId) {
        try {
            var result = db.updateItem(request -> request.tableName(table).key(key(deckId))
                    .conditionExpression("userId = :owner")
                    .updateExpression("SET deleting = if_not_exists(deleting, :token)")
                    .expressionAttributeValues(Map.of(":owner", text(userId), ":token", text(UUID.randomUUID().toString())))
                    .returnValues(ReturnValue.ALL_NEW));
            return result.attributes().get("deleting").s();
        } catch (ConditionalCheckFailedException e) {
            return null;
        }
    }

    TransactWriteItem checkDeleting(int deckId, String userId, String token) {
        return TransactWriteItem.builder().conditionCheck(check -> check.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND deleting = :token")
                .expressionAttributeValues(Map.of(":owner", text(userId), ":token", text(token)))).build();
    }

    public void finishDelete(int deckId, String userId, String token) {
        db.deleteItem(request -> request.tableName(table).key(key(deckId))
                .conditionExpression("userId = :owner AND deleting = :token")
                .expressionAttributeValues(Map.of(":owner", text(userId), ":token", text(token))));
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
