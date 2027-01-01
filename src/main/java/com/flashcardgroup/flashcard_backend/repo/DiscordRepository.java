package com.flashcardgroup.flashcard_backend.repo;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

import java.time.Instant;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.number;
import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.text;

@Repository
@ConditionalOnProperty(name = "discord.enabled", havingValue = "true")
public class DiscordRepository {
    private static final long LINK_SECONDS = 300;
    private static final long PREVIEW_SECONDS = 900;
    private final DynamoDbClient db;
    private final String table;

    public DiscordRepository(DynamoDbClient db, @Value("${discord.table}") String table) {
        this.db = db;
        this.table = table;
    }

    public Optional<String> beginLink(String discordUserId) {
        String challenge = newId();
        var pending = AttributeValue.fromM(Map.of(
                "challenge", text(challenge), "expiresAt", number(now() + LINK_SECONDS)));
        try {
            db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("SET #code = :pending")
                    .conditionExpression("attribute_not_exists(flashcardUserId)")
                    .expressionAttributeNames(Map.of("#code", "code"))
                    .expressionAttributeValues(Map.of(":pending", pending)));
            return Optional.of(challenge);
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    public Optional<String> issueCode(String discordUserId, String challenge, String flashcardUserId) {
        String code = newId();
        long now = now();
        var pending = AttributeValue.fromM(Map.of("value", text(code), "flashcardUserId", text(flashcardUserId),
                "expiresAt", number(now + LINK_SECONDS)));
        try {
            db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("SET #code = :pending")
                    .conditionExpression("attribute_not_exists(flashcardUserId) AND "
                            + "#code.challenge = :challenge AND #code.expiresAt > :now")
                    .expressionAttributeNames(Map.of("#code", "code"))
                    .expressionAttributeValues(Map.of(":pending", pending, ":challenge", text(challenge),
                            ":now", number(now))));
            return Optional.of(code);
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    public ClaimResult claimCode(String discordUserId, String code) {
        var item = get(discordUserId);
        if (item.containsKey("flashcardUserId")) return ClaimResult.ALREADY_LINKED;
        var pending = nested(item, "code");
        long now = now();
        if (!text(code).equals(pending.get("value")) || !unexpired(pending, now)) {
            return ClaimResult.INVALID_CODE;
        }

        try {
            db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("SET flashcardUserId = :userId REMOVE #code")
                    .conditionExpression("attribute_not_exists(flashcardUserId) AND "
                            + "#code.#value = :code AND #code.expiresAt > :now")
                    .expressionAttributeNames(Map.of("#code", "code", "#value", "value"))
                    .expressionAttributeValues(Map.of(":userId", pending.get("flashcardUserId"),
                            ":code", text(code), ":now", number(now))));
            return ClaimResult.LINKED;
        } catch (ConditionalCheckFailedException e) {
            return get(discordUserId).containsKey("flashcardUserId")
                    ? ClaimResult.ALREADY_LINKED : ClaimResult.INVALID_CODE;
        }
    }

    public boolean unlink(String discordUserId) {
        try {
            db.deleteItem(request -> request.tableName(table).key(key(discordUserId))
                    .conditionExpression("attribute_exists(flashcardUserId)"));
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    public Optional<DraftReservation> beginDraft(String discordUserId) {
        String id = newId();
        return beginDraft(discordUserId, id, Map.of("id", text(id), "expiresAt", number(now() + PREVIEW_SECONDS)));
    }

    public Optional<String> beginTranslationSelection(String discordUserId, String word, String responseLanguage, String context) {
        return beginTranslationSelection(discordUserId, word, null, responseLanguage, context);
    }

    public Optional<String> beginTranslationSelection(String discordUserId, String word, String wordLanguage, String responseLanguage, String context) {
        String id = newId();
        var fields = new HashMap<>(Map.of("word", text(word), "responseLanguage", text(responseLanguage)));
        if (context != null && !context.isBlank()) fields.put("context", text(context));
        if (wordLanguage != null && !wordLanguage.isBlank()) fields.put("wordLanguage", text(wordLanguage));
        var lookup = AttributeValue.fromM(fields);
        return beginDraft(discordUserId, id, Map.of("id", text(id),
                "expiresAt", number(now() + PREVIEW_SECONDS), "lookup", lookup)).map(DraftReservation::id);
    }

    public Optional<PendingLookup> takeTranslationSelection(String discordUserId, String id) {
        try {
            var response = db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("REMOVE cardPreview.#lookup")
                    .conditionExpression("attribute_exists(flashcardUserId) AND cardPreview.id = :id "
                            + "AND cardPreview.expiresAt > :now AND attribute_exists(cardPreview.#lookup)")
                    .expressionAttributeNames(Map.of("#lookup", "lookup"))
                    .expressionAttributeValues(Map.of(":id", text(id), ":now", number(now())))
                    .returnValues("ALL_OLD"));
            var original = response.attributes();
            var lookup = nested(nested(original, "cardPreview"), "lookup");
            return Optional.of(new PendingLookup(new DraftReservation(id, original.get("flashcardUserId").s()),
                    lookup.get("word").s(), lookup.get("responseLanguage").s(),
                    lookup.containsKey("context") ? lookup.get("context").s() : null,
                    lookup.containsKey("wordLanguage") ? lookup.get("wordLanguage").s() : null));
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    private Optional<DraftReservation> beginDraft(String discordUserId, String id, Map<String, AttributeValue> fields) {
        try {
            var response = db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("SET cardPreview = :draft")
                    .conditionExpression("attribute_exists(flashcardUserId)")
                    .expressionAttributeValues(Map.of(":draft", AttributeValue.fromM(fields)))
                    .returnValues("ALL_NEW"));
            return Optional.of(new DraftReservation(id, response.attributes().get("flashcardUserId").s()));
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    public boolean completeDraft(String discordUserId, DraftReservation reservation, String json) {
        long now = now();
        var draft = AttributeValue.fromM(Map.of("id", text(reservation.id()), "draft", text(json),
                "expiresAt", number(now + PREVIEW_SECONDS)));
        try {
            db.updateItem(request -> request.tableName(table).key(key(discordUserId))
                    .updateExpression("SET cardPreview = :draft")
                    .conditionExpression("flashcardUserId = :userId AND cardPreview.id = :id "
                            + "AND cardPreview.expiresAt > :now")
                    .expressionAttributeValues(Map.of(":draft", draft, ":userId", text(reservation.flashcardUserId()),
                            ":id", text(reservation.id()), ":now", number(now))));
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    public Optional<StoredDraft> draft(String discordUserId, String id) {
        var item = get(discordUserId);
        var draft = nested(item, "cardPreview");
        if (!item.containsKey("flashcardUserId") || !draft.containsKey("draft")
                || !text(id).equals(draft.get("id")) || !unexpired(draft, now())) {
            return Optional.empty();
        }
        return Optional.of(new StoredDraft(item.get("flashcardUserId").s(), draft.get("draft").s()));
    }

    private Map<String, AttributeValue> get(String discordUserId) {
        return db.getItem(request -> request.tableName(table).key(key(discordUserId)).consistentRead(true)).item();
    }

    private static Map<String, AttributeValue> nested(Map<String, AttributeValue> item, String name) {
        var value = item.get(name);
        return value == null ? Map.of() : value.m();
    }

    private static boolean unexpired(Map<String, AttributeValue> item, long now) {
        var expiry = item.get("expiresAt");
        return expiry != null && Long.parseLong(expiry.n()) > now;
    }

    private static Map<String, AttributeValue> key(String discordUserId) {
        return Map.of("discordUserId", text(discordUserId));
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public enum ClaimResult { LINKED, ALREADY_LINKED, INVALID_CODE }

    public record DraftReservation(String id, String flashcardUserId) {}

    public record PendingLookup(DraftReservation reservation, String word, String responseLanguage, String context, String wordLanguage) {
        public PendingLookup(DraftReservation reservation, String word, String responseLanguage, String context) {
            this(reservation, word, responseLanguage, context, null);
        }
    }

    public record StoredDraft(String flashcardUserId, String json) {}
}
