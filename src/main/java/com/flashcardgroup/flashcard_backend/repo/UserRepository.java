package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.*;

@Repository
public class UserRepository {
    public enum Registration { CREATED, INVALID_IDENTIFIER, USERNAME_TAKEN, EMAIL_TAKEN, CONFLICT }

    private final DynamoDbClient db;
    private final String usersTable;
    private final String identifiersTable;

    public UserRepository(DynamoDbClient db,
                          @Value("${aws.dynamodb.users-table}") String usersTable,
                          @Value("${aws.dynamodb.user-identifiers-table}") String identifiersTable) {
        this.db = db;
        this.usersTable = usersTable;
        this.identifiersTable = identifiersTable;
    }

    public Optional<User> findByUsername(String username) {
        if (!validKey(username)) {
            return Optional.empty();
        }

        var result = db.getItem(request -> request.tableName(usersTable).consistentRead(true)
                .key(Map.of("username", text(username))));
        if (!result.hasItem()) {
            return Optional.empty();
        }
        var item = result.item();
        User user = new User();
        user.setUserId(item.get("userId").s());
        user.setUsername(item.get("username").s());
        user.setEmail(item.get("email").s());
        user.setPasswordHash(item.get("passwordHash").s());
        return Optional.of(user);
    }

    public Registration register(String username, String email, String passwordHash) {
        if (!validKey(username) || !validKey(email)) {
            return Registration.INVALID_IDENTIFIER;
        }

        String userId = UUID.randomUUID().toString();
        var user = TransactWriteItem.builder().put(put -> put.tableName(usersTable)
                .conditionExpression("attribute_not_exists(username)")
                .item(Map.of("username", text(username), "userId", text(userId),
                        "email", text(email), "passwordHash", text(passwordHash)))).build();
        try {
            db.transactWriteItems(request -> request.clientRequestToken(userId).transactItems(
                    user, claimEmail(email, userId)));
            return Registration.CREATED;
        } catch (TransactionCanceledException e) {
            if (failedCondition(e, 0)) {
                return Registration.USERNAME_TAKEN;
            }
            if (failedCondition(e, 1)) {
                return Registration.EMAIL_TAKEN;
            }
            if (e.cancellationReasons().stream().anyMatch(reason -> "TransactionConflict".equals(reason.code()))) {
                return Registration.CONFLICT;
            }
            throw e;
        }
    }

    private TransactWriteItem claimEmail(String value, String userId) {
        return TransactWriteItem.builder().put(put -> put.tableName(identifiersTable)
                .conditionExpression("attribute_not_exists(#value)")
                .expressionAttributeNames(Map.of("#value", "value"))
                .item(Map.of("value", text(value), "type", text("EMAIL"), "userId", text(userId)))).build();
    }

    private static boolean validKey(String key) {
        return !key.isBlank() && key.getBytes(StandardCharsets.UTF_8).length <= 2048;
    }
}
