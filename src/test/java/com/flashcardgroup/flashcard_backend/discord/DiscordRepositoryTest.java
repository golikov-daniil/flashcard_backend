package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

import java.util.ArrayList;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromM;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS;

class DiscordRepositoryTest {
    @Test
    @SuppressWarnings("unchecked")
    void translationSelectionPersistsContextAndReadsOlderPendingLookups() {
        var db = mock(DynamoDbClient.class);
        var requests = new ArrayList<UpdateItemRequest>();
        var oldLookup = Map.of("word", fromS("bank"), "responseLanguage", fromS("en"));
        when(db.updateItem(any(Consumer.class))).thenAnswer(invocation -> {
            Consumer<UpdateItemRequest.Builder> update = invocation.getArgument(0);
            var builder = UpdateItemRequest.builder();
            update.accept(builder);
            var request = builder.build();
            requests.add(request);
            if (request.updateExpression().startsWith("SET")) {
                return UpdateItemResponse.builder().attributes(Map.of("flashcardUserId", fromS("user"))).build();
            }
            return UpdateItemResponse.builder().attributes(Map.of("flashcardUserId", fromS("user"),
                    "cardPreview", fromM(Map.of("lookup", fromM(oldLookup))))).build();
        });
        var repository = new DiscordRepository(db, "table");
        repository.beginTranslationSelection("123", "bank", "en", "uk", "The river bank.").orElseThrow();
        Map<String, AttributeValue> lookup = requests.getFirst().expressionAttributeValues().get(":draft").m().get("lookup").m();
        assertThat(lookup.get("context").s()).isEqualTo("The river bank.");
        assertThat(lookup.get("wordLanguage").s()).isEqualTo("en");
        var old = repository.takeTranslationSelection("123", "id").orElseThrow();
        assertThat(old.context()).isNull();
        assertThat(old.wordLanguage()).isNull();
    }
}
