package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Flashcard;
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

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromN;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS;

@EnabledIfEnvironmentVariable(named = "DISCORD_TEST_DYNAMODB_PORT", matches = "[0-9]{1,5}")
class FlashcardItemLocalTest {
    @Test
    void etymologyRoundTripsAndOlderCardsRemainReadable() {
        String table = "test-cards-" + UUID.randomUUID();
        try (var db = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://127.0.0.1:" + System.getenv("DISCORD_TEST_DYNAMODB_PORT")))
                .region(Region.US_WEST_2)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local"))).build()) {
            db.createTable(request -> request.tableName(table).billingMode(BillingMode.PAY_PER_REQUEST)
                    .keySchema(key -> key.attributeName("deckId").keyType(KeyType.HASH),
                            key -> key.attributeName("back").keyType(KeyType.RANGE))
                    .attributeDefinitions(attribute -> attribute.attributeName("deckId").attributeType(ScalarAttributeType.N),
                            attribute -> attribute.attributeName("back").attributeType(ScalarAttributeType.S)));
            try {
                var card = new Flashcard();
                card.setDeckId(1); card.setFront("river edge"); card.setBack("bank");
                card.setStage(1); card.setLastReviewed(123L); card.setEtymology("Old Norse banki");
                db.putItem(request -> request.tableName(table).item(FlashcardItem.write(card)));
                var stored = db.getItem(request -> request.tableName(table)
                        .key(Map.of("deckId", fromN("1"), "back", fromS("bank"))).consistentRead(true)).item();
                assertThat(FlashcardItem.read(stored).getEtymology()).isEqualTo("Old Norse banki");
                card.setBack("old"); card.setEtymology(null);
                var old = FlashcardItem.write(card);
                assertThat(old).doesNotContainKey("etymology");
                db.putItem(request -> request.tableName(table).item(old));
                var storedOld = db.getItem(request -> request.tableName(table)
                        .key(Map.of("deckId", fromN("1"), "back", fromS("old"))).consistentRead(true)).item();
                assertThat(FlashcardItem.read(storedOld).getEtymology()).isNull();
            } finally {
                db.deleteTable(request -> request.tableName(table));
            }
        }
    }
}
