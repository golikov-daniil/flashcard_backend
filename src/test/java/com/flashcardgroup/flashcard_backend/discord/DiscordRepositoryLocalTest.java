package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static com.flashcardgroup.flashcard_backend.repo.DiscordRepository.ClaimResult.*;
import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromN;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS;

@EnabledIfEnvironmentVariable(named = "DISCORD_TEST_DYNAMODB_PORT", matches = "[0-9]{1,5}")
class DiscordRepositoryLocalTest {
    @Test
    void linksAndPreviewsUseOneItemPerDiscordUser() {
        var endpoint = URI.create("http://127.0.0.1:" + System.getenv("DISCORD_TEST_DYNAMODB_PORT"));
        String table = "test-discord-" + UUID.randomUUID();
        try (var db = DynamoDbClient.builder().endpointOverride(endpoint).region(Region.US_WEST_2)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build()) {
            db.createTable(request -> request.tableName(table).billingMode(BillingMode.PAY_PER_REQUEST)
                    .keySchema(key -> key.attributeName("discordUserId").keyType(KeyType.HASH))
                    .attributeDefinitions(attribute -> attribute.attributeName("discordUserId")
                            .attributeType(ScalarAttributeType.S)));
            try {
                var repository = new DiscordRepository(db, table);
                var key = Map.of("discordUserId", fromS("456"));
                String challenge = repository.beginLink("456").orElseThrow();
                assertThat(repository.issueCode("789", challenge, "other")).isEmpty();
                assertThat(repository.issueCode("456", "wrong", "other")).isEmpty();
                String firstCode = repository.issueCode("456", challenge, "user-one").orElseThrow();
                assertThat(repository.issueCode("456", challenge, "other")).isEmpty();
                assertThat(repository.claimCode("789", firstCode)).isEqualTo(INVALID_CODE);
                assertThat(repository.claimCode("456", "wrong")).isEqualTo(INVALID_CODE);

                db.updateItem(request -> request.tableName(table).key(key).updateExpression("SET #code.expiresAt = :past")
                        .expressionAttributeNames(Map.of("#code", "code"))
                        .expressionAttributeValues(Map.of(":past", fromN("1"))));
                assertThat(repository.claimCode("456", firstCode)).isEqualTo(INVALID_CODE);

                String code = repository.issueCode("456", repository.beginLink("456").orElseThrow(), "user-one")
                        .orElseThrow();
                assertThat(repository.claimCode("456", code)).isEqualTo(LINKED);
                assertThat(repository.claimCode("456", code)).isEqualTo(ALREADY_LINKED);
                assertThat(repository.beginLink("456")).isEmpty();

                var before = db.getItem(request -> request.tableName(table).key(key).consistentRead(true)).item();
                assertThat(before.keySet()).containsExactlyInAnyOrder("discordUserId", "flashcardUserId");
                assertThat(before.get("flashcardUserId").s()).isEqualTo("user-one");

                var first = repository.beginDraft("456").orElseThrow();
                assertThat(repository.draft("456", first.id())).isEmpty();
                var second = repository.beginDraft("456").orElseThrow();
                assertThat(repository.completeDraft("456", first, "{}")).isFalse();
                assertThat(repository.completeDraft("456", second, "{\"front\":\"word\"}")).isTrue();
                assertThat(repository.draft("456", first.id())).isEmpty();
                assertThat(repository.draft("789", second.id())).isEmpty();
                assertThat(repository.draft("456", second.id()))
                        .contains(new DiscordRepository.StoredDraft("user-one", "{\"front\":\"word\"}"));

                var after = db.getItem(request -> request.tableName(table).key(key).consistentRead(true)).item();
                assertThat(after.keySet()).containsExactlyInAnyOrder("discordUserId", "flashcardUserId", "cardPreview");
                db.updateItem(request -> request.tableName(table).key(key).updateExpression("SET cardPreview.expiresAt = :past")
                        .expressionAttributeValues(Map.of(":past", fromN("1"))));
                assertThat(repository.draft("456", second.id())).isEmpty();
                assertThat(repository.completeDraft("456", second, "{}")).isFalse();

                String picker = repository.beginTranslationSelection("456", "dog", "en", "word_language", "The dog ran home.").orElseThrow();
                assertThat(repository.takeTranslationSelection("789", picker)).isEmpty();
                var picked = repository.takeTranslationSelection("456", picker).orElseThrow();
                assertThat(picked.word()).isEqualTo("dog");
                assertThat(picked.responseLanguage()).isEqualTo("word_language");
                assertThat(picked.wordLanguage()).isEqualTo("en");
                assertThat(picked.context()).isEqualTo("The dog ran home.");
                assertThat(picked.reservation().flashcardUserId()).isEqualTo("user-one");
                assertThat(repository.takeTranslationSelection("456", picker)).isEmpty();
                assertThat(repository.completeDraft("456", picked.reservation(), "{}")).isTrue();

                String noContext = repository.beginTranslationSelection("456", "dog", "en", null).orElseThrow();
                assertThat(repository.takeTranslationSelection("456", noContext).orElseThrow().context()).isNull();

                assertThat(repository.unlink("456")).isTrue();
                assertThat(repository.unlink("456")).isFalse();
                assertThat(repository.beginDraft("456")).isEmpty();
                assertThat(repository.claimCode("456", code)).isEqualTo(INVALID_CODE);
            } finally {
                db.deleteTable(request -> request.tableName(table));
            }
        }
    }
}
