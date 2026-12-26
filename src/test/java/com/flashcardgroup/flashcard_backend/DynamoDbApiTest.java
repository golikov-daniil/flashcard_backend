package com.flashcardgroup.flashcard_backend;

import com.flashcardgroup.flashcard_backend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.*;

@SpringBootTest
@AutoConfigureMockMvc
class DynamoDbApiTest {
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper json;

    // Use the SDK's actual request builders and paginators, stubbing only the network calls.
    @MockitoBean(answers = Answers.CALLS_REAL_METHODS)
    DynamoDbClient db;

    private String token(long userId) {
        return "Bearer " + jwt.generateToken(userId, 60);
    }

    private static GetItemResponse deck() {
        return GetItemResponse.builder().item(Map.of("userId", fromS("1"))).build();
    }

    private static Map<String, AttributeValue> card(String back) {
        return Map.of("deckId", fromN("9"),
                "front", fromS("front"), "back", fromS(back), "stage", fromN("4"),
                "lastReviewed", fromN("1234567890"));
    }

    private static TransactionCanceledException cardConflict() {
        return TransactionCanceledException.builder().cancellationReasons(
                CancellationReason.builder().code("None").build(),
                CancellationReason.builder().code("ConditionalCheckFailed").build()).build();
    }

    @Test
    void loginReadsImportedHashByStringIdAndKeepsNumericJwtSubject() throws Exception {
        var user = Map.of("userId", fromS("7"), "username", fromS("Reader"),
                "email", fromS("reader@example.org"), "passwordHash", fromS(encoder.encode("bookworm")));
        doReturn(ScanResponse.builder().items(List.of(user)).build()).when(db).scan(any(ScanRequest.class));
        doReturn(GetItemResponse.builder().item(user).build()).when(db).getItem(any(GetItemRequest.class));

        var response = mvc.perform(post("/login").contentType(APPLICATION_JSON)
                        .content("""
                                {"username":"READER","password":"bookworm"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse();
        String signed = json.readTree(response.getContentAsString()).get("token").asString();
        assertThat(jwt.parseToken(signed).getSubject()).isEqualTo("7");
        verify(db).getItem(argThat((GetItemRequest get) -> get.tableName().equals("test-users")
                && get.key().get("userId").equals(fromS("7"))));
    }

    @Test
    void aLostRegistrationRaceRechecksEmailBeforeAllocatingAnotherId() throws Exception {
        var empty = ScanResponse.builder().build();
        var other = ScanResponse.builder().items(List.of(Map.of("userId", fromS("1"),
                "username", fromS("other"), "email", fromS("READER@example.org")))).build();
        doReturn(empty, empty, other, other).when(db).scan(any(ScanRequest.class));
        doThrow(ConditionalCheckFailedException.builder().build()).when(db).putItem(any(PutItemRequest.class));

        mvc.perform(post("/register").contentType(APPLICATION_JSON)
                        .content("""
                                {"username":"reader","email":"reader@example.org","password":"bookworm"}
                                """))
                .andExpect(status().isConflict());
        var saved = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(db).putItem(saved.capture());
        assertThat(saved.getValue().conditionExpression()).isEqualTo("attribute_not_exists(userId)");
        assertThat(encoder.matches("bookworm", saved.getValue().item().get("passwordHash").s())).isTrue();
    }

    @Test
    void deckReadsFollowTablePaginationAndMapImportedTypes() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        var key = Map.of("back", fromS("a"), "deckId", fromN("9"));
        var card = Map.of("cardId", fromS("2147483648"), "deckId", fromN("9"),
                "front", fromS("fruit"), "back", fromS("apple"), "stage", fromN("2"),
                "lastReviewed", fromN("1"), "example", fromNul(true),
                "translations", fromM(Map.of("ru", fromS("яблоко"))));
        doReturn(QueryResponse.builder().lastEvaluatedKey(key).build(),
                QueryResponse.builder().items(List.of(card)).build()).when(db).query(any(QueryRequest.class));

        mvc.perform(get("/reviewable-cards/9").header("Authorization", token(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].CardID").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].Back").value("apple"))
                .andExpect(jsonPath("$[0].DeckID").value(9))
                .andExpect(jsonPath("$[0].Translations.ru").value("яблоко"));
        var queries = ArgumentCaptor.forClass(QueryRequest.class);
        verify(db, times(2)).query(queries.capture());
        assertThat(queries.getValue().tableName()).isEqualTo("test-cards");
        assertThat(queries.getValue().indexName()).isNull();
        assertThat(queries.getValue().consistentRead()).isTrue();
        assertThat(queries.getValue().exclusiveStartKey()).isEqualTo(key);
        assertThat(queries.getValue().expressionAttributeValues()).containsValue(fromN("9"));
    }

    @Test
    void deckCountsIncludeEveryPageOfTheCardsTable() throws Exception {
        var deck = Map.of("deckId", fromS("9"), "name", fromS("Words"));
        doReturn(ScanResponse.builder().items(List.of(deck)).build()).when(db).scan(any(ScanRequest.class));
        var key = Map.of("deckId", fromN("9"), "back", fromS("Apfel"));
        doReturn(QueryResponse.builder().lastEvaluatedKey(key).count(5).build(),
                QueryResponse.builder().count(3).build()).when(db).query(any(QueryRequest.class));

        mvc.perform(get("/user-decks").header("Authorization", token(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].CardCount").value(8));
        var query = ArgumentCaptor.forClass(QueryRequest.class);
        verify(db, times(2)).query(query.capture());
        assertThat(query.getValue().indexName()).isNull();
        assertThat(query.getValue().select()).isEqualTo(Select.COUNT);
        assertThat(query.getValue().exclusiveStartKey()).isEqualTo(key);
    }

    @Test
    void anotherUsersDeckIsSkippedBeforeReadingCardsOrWriting() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        mvc.perform(get("/all-cards/9")).andExpect(status().isUnauthorized());
        mvc.perform(get("/all-cards/9").header("Authorization", token(2)))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "fruit")
                        .param("Back", "apple").header("Authorization", token(2)))
                .andExpect(status().isNotFound());
        var payload = """
                {"DeckID":9,"Back":"apple","Remembered":true}
                """;
        mvc.perform(post("/update-card").contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/update-card").header("Authorization", token(2))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isNotFound());
        verify(db, never()).getItem(argThat((GetItemRequest req) -> req.tableName().equals("test-cards")));
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void multipartCreationWritesOneCardWithTranslationsAndOwnerCondition() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db)
                .transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "fruit")
                        .param("Back", "Äpfel").param("Translations", "{\"de\":\"Apfel\"}")
                        .header("Authorization", token(1)))
                .andExpect(status().isCreated());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var actions = writes.getValue().transactItems();
        assertThat(actions).hasSize(2);
        assertThat(actions.getFirst().conditionCheck().key()).containsEntry("deckId", fromS("9"));
        assertThat(actions.getFirst().conditionCheck().expressionAttributeValues()).containsValue(fromS("1"));
        var put = actions.getLast().put();
        assertThat(put.tableName()).isEqualTo("test-cards");
        assertThat(put.conditionExpression()).isEqualTo("attribute_not_exists(deckId)");
        assertThat(put.item()).containsEntry("deckId", fromN("9")).containsEntry("stage", fromN("1"))
                .containsEntry("back", fromS("Äpfel")).doesNotContainKeys("normalizedBack", "cardId")
                .containsEntry("translations", fromM(Map.of("de", fromS("Apfel"))));
        verify(db, never()).query(any(QueryRequest.class));
    }

    @Test
    void duplicateIsRejectedByOneConditionalWrite() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        doThrow(cardConflict()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "beautiful")
                        .param("Back", "schön").header("Authorization", token(1)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Flashcard with the same back already exists in this deck."));
        verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(db, never()).query(any(QueryRequest.class));
    }

    @Test
    void concurrentReviewReturnsConflictAndNeverReplacesTheCard() throws Exception {
        doReturn(deck(), GetItemResponse.builder().item(card("Schön")).build())
                .when(db).getItem(any(GetItemRequest.class));
        doThrow(cardConflict()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(post("/update-card").header("Authorization", token(1)).contentType(APPLICATION_JSON)
                        .content("""
                                {"DeckID":9,"Back":"Schön","Remembered":true}
                                """))
                .andExpect(status().isConflict());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var update = writes.getValue().transactItems().getLast().update();
        var key = Map.of("deckId", fromN("9"), "back", fromS("Schön"));
        verify(db).getItem(argThat((GetItemRequest get) -> get.tableName().equals("test-cards")
                && get.consistentRead() && get.key().equals(key)));
        assertThat(update.key()).isEqualTo(key);
        assertThat(update.conditionExpression()).isEqualTo("#stage = :old AND lastReviewed = :previous");
        assertThat(update.expressionAttributeValues()).containsEntry(":old", fromN("4"))
                .containsEntry(":next", fromN("5")).containsEntry(":previous", fromN("1234567890"));
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).putItem(any(PutItemRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"CardID\":8,\"Remembered\":false}", "{\"DeckID\":9,\"CardID\":8,\"Remembered\":false}"})
    void reviewsWithoutTheCompositeKeyAreRejectedBeforeReadingOrWriting(String payload) throws Exception {
        mvc.perform(post("/update-card").header("Authorization", token(1)).contentType(APPLICATION_JSON)
                        .content(payload)).andExpect(status().isBadRequest());
        verifyNoInteractions(db);
    }

    @Test
    void reviewUpdatesOnlyTheExactCardAndPreservesOwnershipCheck() throws Exception {
        doReturn(deck(), GetItemResponse.builder().item(card("schön")).build())
                .when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db)
                .transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(post("/update-card").header("Authorization", token(1)).contentType(APPLICATION_JSON)
                        .content("""
                                {"DeckID":9,"Back":"schön","Remembered":false}
                                """))
                .andExpect(status().isOk());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var actions = writes.getValue().transactItems();
        assertThat(actions.getFirst().conditionCheck().key()).isEqualTo(Map.of("deckId", fromS("9")));
        assertThat(actions.getFirst().conditionCheck().expressionAttributeValues()).containsValue(fromS("1"));
        var update = actions.getLast().update();
        assertThat(update.key()).isEqualTo(Map.of("deckId", fromN("9"), "back", fromS("schön")));
        assertThat(update.expressionAttributeValues()).containsEntry(":next", fromN("3"));
        verify(db, never()).scan(any(ScanRequest.class));
        verify(db, never()).query(any(QueryRequest.class));
    }
}
