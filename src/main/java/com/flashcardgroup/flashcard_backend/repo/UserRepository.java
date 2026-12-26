package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.comparisonKey;
import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.text;

@Repository
public class UserRepository {
    public enum Registration { CREATED, USERNAME_TAKEN, EMAIL_TAKEN }

    private final DynamoDbClient db;
    private final String table;

    public UserRepository(DynamoDbClient db, @Value("${aws.dynamodb.users-table}") String table) {
        this.db = db;
        this.table = table;
    }

    public Optional<User> findById(long userId) {
        var result = db.getItem(request -> request.tableName(table).consistentRead(true)
                .key(Map.of("userId", text(Long.toString(userId)))));
        if (!result.hasItem()) {
            return Optional.empty();
        }
        var item = result.item();
        User user = new User();
        user.setUserId(Integer.valueOf(item.get("userId").s()));
        user.setUsername(item.get("username").s());
        user.setEmail(item.get("email").s());
        user.setPasswordHash(item.get("passwordHash").s());
        return Optional.of(user);
    }

    public Optional<User> findByUsername(String username) {
        String key = comparisonKey(username);
        return scan("userId, username")
                .filter(item -> comparisonKey(item.get("username").s()).equals(key))
                .findFirst()
                .flatMap(item -> findById(Long.parseLong(item.get("userId").s())));
    }

    public Registration register(String username, String email, String passwordHash) {
        String nameKey = comparisonKey(username);
        String emailKey = comparisonKey(email);

        for (int attempt = 0; attempt < 5; attempt++) {
            // Pick the next ID BEFORE checking uniqueness. Concurrent signups compete for
            // that same key, so the loser must recheck both fields before trying again.
            int lastId = scan("userId").mapToInt(item -> Integer.parseInt(item.get("userId").s()))
                    .max().orElse(0);
            int candidate = Math.incrementExact(lastId);
            var users = scan("username, email").iterator();
            while (users.hasNext()) {
                var item = users.next();
                if (comparisonKey(item.get("username").s()).equals(nameKey)) {
                    return Registration.USERNAME_TAKEN;
                }
                if (comparisonKey(item.get("email").s()).equals(emailKey)) {
                    return Registration.EMAIL_TAKEN;
                }
            }
            try {
                db.putItem(request -> request.tableName(table)
                        .conditionExpression("attribute_not_exists(userId)")
                        .item(Map.of("userId", text(Integer.toString(candidate)), "username", text(username),
                                "email", text(email), "passwordHash", text(passwordHash))));
                return Registration.CREATED;
            } catch (ConditionalCheckFailedException concurrentRegistration) {
                // Another app instance claimed the ID between the scan and put.
            }
        }
        throw new IllegalStateException("Registration is busy. Please retry.");
    }

    private Stream<Map<String, AttributeValue>> scan(String projection) {
        ScanRequest request = ScanRequest.builder().tableName(table).consistentRead(true)
                .projectionExpression(projection).build();
        return db.scanPaginator(request).items().stream();
    }
}
