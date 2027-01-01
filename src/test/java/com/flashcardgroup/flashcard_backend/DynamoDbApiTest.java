package com.flashcardgroup.flashcard_backend;

import com.flashcardgroup.flashcard_backend.security.JwtService;
import com.flashcardgroup.flashcard_backend.repo.DeckRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    @Autowired DeckRepository decks;

    // Use the SDK's actual request builders and paginators, stubbing only the network calls.
    @MockitoBean(answers = Answers.CALLS_REAL_METHODS)
    DynamoDbClient db;

    @MockitoBean
    S3Client s3;

    private static final String OWNER = "a5371a57-c7d0-435a-920b-3db1c7704541";

    private String token(String userId) {
        return "Bearer " + jwt.generateToken(userId, "reader", 60);
    }

    private static GetItemResponse deck() {
        return GetItemResponse.builder().item(Map.of("userId", fromS(OWNER))).build();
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

    @ParameterizedTest
    @ValueSource(strings = {"7", OWNER})
    void loginUsesTheExactUsernameAndReturnsTheStableId(String userId) throws Exception {
        var user = Map.of("userId", fromS(userId), "username", fromS("Réader"),
                "email", fromS("reader@example.org"), "passwordHash", fromS(encoder.encode("bookworm")));
        doReturn(GetItemResponse.builder().item(user).build())
                .when(db).getItem(any(GetItemRequest.class));

        var response = mvc.perform(post("/login").contentType(APPLICATION_JSON)
                        .content("""
                                {"username":"Réader","password":"bookworm"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse();
        String signed = json.readTree(response.getContentAsString()).get("token").asString();
        assertThat(jwt.parseToken(signed).getSubject()).isEqualTo(userId);
        mvc.perform(get("/get-username").header("Authorization", "Bearer " + signed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").isString())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.username").value("Réader"));

        verify(db).getItem(argThat((GetItemRequest get) -> get.tableName().equals("test-users")
                && get.consistentRead() && get.key().equals(Map.of("username", fromS("Réader")))));
        verify(db).getItem(any(GetItemRequest.class));
        verify(db, never()).scan(any(ScanRequest.class));
    }

    @Test
    void missingUsernameDoesNotReadIdentifiersOrFallBackToScanning() throws Exception {
        doReturn(GetItemResponse.builder().build()).when(db).getItem(any(GetItemRequest.class));
        mvc.perform(post("/login").contentType(APPLICATION_JSON)
                        .content("""
                                {"username":"unknown","password":"bookworm"}
                                """))
                .andExpect(status().isUnauthorized());
        verify(db).getItem(any(GetItemRequest.class));
        verify(db, never()).scan(any(ScanRequest.class));
    }

    @Test
    void rejectsBlankJwtSubjectBeforeAccessingData() throws Exception {
        mvc.perform(get("/get-username").header("Authorization", token(" ")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(db);
    }

    @Test
    void deckEndpointsRequireAuthenticationAndValidateName() throws Exception {
        mvc.perform(get("/lookup-web/word")).andExpect(status().isUnauthorized());
        mvc.perform(post("/decks").contentType(APPLICATION_JSON).content("{\"Name\":\"Words\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/decks/9")).andExpect(status().isUnauthorized());
        mvc.perform(post("/decks").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"Name\":\"   \"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(db);
    }

    @Test
    void createDeckUsesOwnerAndConditionalInsert() throws Exception {
        doReturn(PutItemResponse.builder().build()).when(db).putItem(any(PutItemRequest.class));
        mvc.perform(post("/decks").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"Name\":\" Words \" ,\"Description\":\"German\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.Name").value("Words"))
                .andExpect(jsonPath("$.UserID").value(OWNER)).andExpect(jsonPath("$.CardCount").value(0));
        var put = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(db).putItem(put.capture());
        assertThat(put.getValue().conditionExpression()).isEqualTo("attribute_not_exists(deckId)");
        assertThat(put.getValue().item()).containsEntry("userId", fromS(OWNER))
                .containsEntry("cardCount", fromN("0"));
    }

    @Test
    void deleteLocksOwnedDeckAndDeletesCardsBeforeDeck() throws Exception {
        doReturn(UpdateItemResponse.builder().attributes(Map.of("deleting", fromS("lock"))).build())
                .when(db).updateItem(any(UpdateItemRequest.class));
        doReturn(QueryResponse.builder().items(Map.of("deckId", fromN("9"), "back", fromS("apple"), "imageNo", fromS("flashcards/9/image.png")),
                Map.of("deckId", fromN("9"), "back", fromS("banana"), "imageNo", fromNul(true))).build())
                .when(db).query(any(QueryRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        doReturn(DeleteItemResponse.builder().build()).when(db).deleteItem(any(DeleteItemRequest.class));
        mvc.perform(delete("/decks/9").header("Authorization", token(OWNER))).andExpect(status().isNoContent());
        var order = inOrder(db, s3);
        order.verify(db).updateItem(argThat((UpdateItemRequest u) -> u.conditionExpression().equals("userId = :owner")
                && u.expressionAttributeValues().get(":owner").equals(fromS(OWNER))));
        order.verify(db).query(argThat((QueryRequest q) -> q.projectionExpression().equals("deckId, #back, imageNo")
                && q.expressionAttributeNames().get("#back").equals("back")));
        order.verify(s3).deleteObject(argThat((DeleteObjectRequest d) -> d.bucket().equals("test-bucket")
                && d.key().equals("flashcards/9/image.png")));
        order.verify(db).transactWriteItems(argThat((TransactWriteItemsRequest t) ->
                t.transactItems().getFirst().conditionCheck().expressionAttributeValues().get(":token").equals(fromS("lock"))
                && t.transactItems().getLast().delete().key().equals(Map.of("deckId", fromN("9"), "back", fromS("apple")))));
        order.verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(s3, times(1)).deleteObject(any(DeleteObjectRequest.class));
        order.verify(db).deleteItem(argThat((DeleteItemRequest d) -> d.conditionExpression().contains("deleting = :token")));
    }

    @Test
    void deleteAnotherOwnersDeckDoesNotTouchCards() throws Exception {
        doThrow(ConditionalCheckFailedException.builder().build()).when(db).updateItem(any(UpdateItemRequest.class));
        mvc.perform(delete("/decks/9").header("Authorization", token(OWNER))).andExpect(status().isNotFound());
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).deleteItem(any(DeleteItemRequest.class));
        verifyNoInteractions(s3);
    }

    @Test
    void failedImageDeleteLeavesCardAndDeckForRetry() throws Exception {
        doReturn(UpdateItemResponse.builder().attributes(Map.of("deleting", fromS("lock"))).build())
                .when(db).updateItem(any(UpdateItemRequest.class));
        doReturn(QueryResponse.builder().items(Map.of("deckId", fromN("9"), "back", fromS("apple"),
                "imageNo", fromS("flashcards/9/image.png"))).build()).when(db).query(any(QueryRequest.class));
        doThrow(S3Exception.builder().statusCode(503).message("unavailable").build())
                .doReturn(null).when(s3).deleteObject(any(DeleteObjectRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        doReturn(DeleteItemResponse.builder().build()).when(db).deleteItem(any(DeleteItemRequest.class));

        mvc.perform(delete("/decks/9").header("Authorization", token(OWNER)))
                .andExpect(status().isInternalServerError());
        verify(db, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(db, never()).deleteItem(any(DeleteItemRequest.class));

        mvc.perform(delete("/decks/9").header("Authorization", token(OWNER))).andExpect(status().isNoContent());
        verify(s3, times(2)).deleteObject(any(DeleteObjectRequest.class));
        verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(db).deleteItem(any(DeleteItemRequest.class));
    }

    @Test
    void cardDeletionRequiresAuthenticationAndValidKey() throws Exception {
        mvc.perform(delete("/flashcards").contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\"word\"}")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\"   \"}")).andExpect(status().isBadRequest());
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"Back\":\"word\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(db, s3);
    }

    @Test
    void cardDeletionChecksOwnershipAndMissingCards() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        mvc.perform(delete("/flashcards").header("Authorization", token("different-owner"))
                .contentType(APPLICATION_JSON).content("{\"DeckID\":9,\"Back\":\"word\"}"))
                .andExpect(status().isNotFound());
        verify(db, times(1)).getItem(any(GetItemRequest.class));
        verify(db, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
        verifyNoInteractions(s3);

        reset(db);
        doReturn(deck(), GetItemResponse.builder().build()).when(db).getItem(any(GetItemRequest.class));
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER))
                .contentType(APPLICATION_JSON).content("{\"DeckID\":9,\"Back\":\"word\"}"))
                .andExpect(status().isNotFound());
        verify(db, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
        verifyNoInteractions(s3);
    }

    @Test
    void cardDeletionLocksExactKeyDeletesImageAndDecrementsCountAtomically() throws Exception {
        var item = Map.of("deckId", fromN("9"), "back", fromS(" Schön "),
                "deleting", fromS("existing-lock"), "imageNo", fromS("flashcards/9/image.png"));
        doReturn(deck(), GetItemResponse.builder().item(item).build(), GetItemResponse.builder().item(item).build())
                .when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\" Schön \"}"))
                .andExpect(status().isNoContent());
        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db, times(2)).transactWriteItems(writes.capture());
        var lock = writes.getAllValues().getFirst().transactItems();
        assertThat(lock.getFirst().conditionCheck().expressionAttributeValues()).containsEntry(":owner", fromS(OWNER));
        assertThat(lock.getLast().update().key()).containsEntry("back", fromS(" Schön "));
        assertThat(lock.getLast().update().expressionAttributeValues()).containsEntry(":token", fromS("existing-lock"));
        var finish = writes.getAllValues().getLast().transactItems();
        assertThat(finish.getFirst().update().conditionExpression()).contains("cardCount > :zero", "attribute_not_exists(deleting)");
        assertThat(finish.getFirst().update().expressionAttributeValues()).containsEntry(":minusOne", fromN("-1"));
        assertThat(finish.getLast().delete().key()).isEqualTo(Map.of("deckId", fromN("9"), "back", fromS(" Schön ")));
        assertThat(finish.getLast().delete().expressionAttributeValues()).containsEntry(":token", fromS("existing-lock"));
        var order = inOrder(db, s3);
        order.verify(db).transactWriteItems(argThat((TransactWriteItemsRequest t) -> t.transactItems().getFirst().conditionCheck() != null));
        order.verify(s3).deleteObject(argThat((DeleteObjectRequest d) -> d.key().equals("flashcards/9/image.png")));
        order.verify(db).transactWriteItems(argThat((TransactWriteItemsRequest t) -> t.transactItems().getFirst().update() != null));
    }

    @Test
    void cardDeletionFailureKeepsCardAndCounterForRetry() throws Exception {
        var item = Map.of("deckId", fromN("9"), "back", fromS("apple"),
                "deleting", fromS("lock"), "imageNo", fromS("flashcards/9/image.png"));
        var locked = GetItemResponse.builder().item(item).build();
        doReturn(deck(), locked, locked, deck(), locked, locked).when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        doThrow(S3Exception.builder().statusCode(503).message("unavailable").build())
                .doReturn(null).when(s3).deleteObject(any(DeleteObjectRequest.class));
        var request = delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\"apple\"}");
        mvc.perform(request).andExpect(status().isInternalServerError());
        verify(db, times(1)).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(request).andExpect(status().isNoContent());
        verify(db, times(3)).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(s3, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void cardWithoutImageIsDeletedWithoutCallingS3() throws Exception {
        var item = Map.of("deckId", fromN("9"), "back", fromS("apple"), "deleting", fromS("lock"), "imageNo", fromNul(true));
        doReturn(deck(), GetItemResponse.builder().item(item).build(), GetItemResponse.builder().item(item).build())
                .when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\"apple\"}")).andExpect(status().isNoContent());
        verifyNoInteractions(s3);
        verify(db, times(2)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void cardDeletionReportsConflictWhenLockFails() throws Exception {
        doReturn(deck(), GetItemResponse.builder().item(card("apple")).build())
                .when(db).getItem(any(GetItemRequest.class));
        doThrow(cardConflict()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(delete("/flashcards").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                .content("{\"DeckID\":9,\"Back\":\"apple\"}"))
                .andExpect(status().isConflict());
        verify(db, times(1)).transactWriteItems(any(TransactWriteItemsRequest.class));
        verifyNoInteractions(s3);
    }

    private static final String REGISTRATION = """
            {"username":"Réader","email":"READER@example.org","password":"bookworm"}
            """;

    @Test
    void registrationConditionallyWritesTheUserAndEmailClaimInOneTransaction() throws Exception {
        doReturn(TransactWriteItemsResponse.builder().build()).when(db)
                .transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(post("/register").contentType(APPLICATION_JSON).content(REGISTRATION))
                .andExpect(status().isCreated());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var actions = writes.getValue().transactItems();
        assertThat(actions).hasSize(2);
        var user = actions.getFirst().put();
        var userId = user.item().get("userId");
        assertThat(UUID.fromString(userId.s()).version()).isEqualTo(4);
        assertThat(user.tableName()).isEqualTo("test-users");
        assertThat(user.conditionExpression()).isEqualTo("attribute_not_exists(username)");
        assertThat(user.item()).containsEntry("username", fromS("Réader"))
                .containsEntry("email", fromS("READER@example.org")).doesNotContainKeys("password", "displayUsername");
        assertThat(encoder.matches("bookworm", user.item().get("passwordHash").s())).isTrue();
        var email = actions.getLast().put();
        assertThat(email.tableName()).isEqualTo("test-user-identifiers");
        assertThat(email.conditionExpression()).isEqualTo("attribute_not_exists(#value)");
        assertThat(email.expressionAttributeNames()).containsEntry("#value", "value");
        assertThat(email.item()).isEqualTo(Map.of(
                "userId", userId, "value", fromS("READER@example.org"), "type", fromS("EMAIL")));
        verify(db, never()).scan(any(ScanRequest.class));
        verify(db, never()).getItem(any(GetItemRequest.class));
        verify(db, never()).putItem(any(PutItemRequest.class));
    }

    @ParameterizedTest
    @CsvSource({
            "ConditionalCheckFailed, None, 409, Username already exists",
            "None, ConditionalCheckFailed, 409, Email already exists",
            "TransactionConflict, None, 409, Registration in progress. Please retry.",
            "None, ProvisionedThroughputExceeded, 500, Error registering user"
    })
    void registrationReportsWhichClaimFailed(String username, String email, int status, String message) throws Exception {
        var failure = TransactionCanceledException.builder().cancellationReasons(
                CancellationReason.builder().code(username).build(),
                CancellationReason.builder().code(email).build()).build();
        doThrow(failure).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(post("/register").contentType(APPLICATION_JSON).content(REGISTRATION))
                .andExpect(status().is(status)).andExpect(content().string(message));
        verify(db, never()).putItem(any(PutItemRequest.class));
    }

    @Test
    void blankUsernameCannotBecomeAKey() throws Exception {
        mvc.perform(post("/register").contentType(APPLICATION_JSON)
                        .content(REGISTRATION.replace("Réader", "   ")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(db);
    }

    @Test
    void deckReadsFollowTablePaginationAndReturnTranslations() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        var key = Map.of("back", fromS("a"), "deckId", fromN("9"));
        var card = Map.of("deckId", fromN("9"),
                "front", fromS("fruit"), "back", fromS("apple"), "stage", fromN("2"),
                "lastReviewed", fromN("1"), "example", fromNul(true),
                "translations", fromM(Map.of("ru", fromS("яблоко"))));
        doReturn(QueryResponse.builder().lastEvaluatedKey(key).build(),
                QueryResponse.builder().items(List.of(card)).build()).when(db).query(any(QueryRequest.class));

        mvc.perform(get("/reviewable-cards/9").header("Authorization", token(OWNER)))
                .andExpect(status().isOk())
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
    void deckListReturnsStoredCountsWithoutQueryingCardsAcrossDeckPages() throws Exception {
        var first = Map.of("deckId", fromS("9"), "name", fromS("Words"), "cardCount", fromN("0"));
        var second = Map.of("deckId", fromS("2"), "name", fromS("Verbs"), "description", fromS("Practice"),
                "cardCount", fromN("12"));
        var cursor = Map.of("deckId", fromS("9"));
        doReturn(ScanResponse.builder().items(List.of(first)).lastEvaluatedKey(cursor).build(),
                ScanResponse.builder().items(List.of(second)).build()).when(db).scan(any(ScanRequest.class));

        mvc.perform(get("/user-decks"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(db);

        mvc.perform(get("/user-decks").header("Authorization", token(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].DeckID").value(2))
                .andExpect(jsonPath("$[0].UserID").value(OWNER))
                .andExpect(jsonPath("$[0].Name").value("Verbs"))
                .andExpect(jsonPath("$[0].Description").value("Practice"))
                .andExpect(jsonPath("$[0].CardCount").value(12))
                .andExpect(jsonPath("$[1].DeckID").value(9))
                .andExpect(jsonPath("$[1].CardCount").value(0));

        var scans = ArgumentCaptor.forClass(ScanRequest.class);
        verify(db, times(2)).scan(scans.capture());
        assertThat(scans.getAllValues()).allSatisfy(scan -> {
            assertThat(scan.tableName()).isEqualTo("test-decks");
            assertThat(scan.filterExpression()).isEqualTo("userId = :owner");
            assertThat(scan.expressionAttributeValues()).containsEntry(":owner", fromS(OWNER));
        });
        assertThat(scans.getValue().exclusiveStartKey()).isEqualTo(cursor);
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).getItem(any(GetItemRequest.class));
    }

    @Test
    void deckListRejectsMissingCounter() {
        var deck = Map.of("deckId", fromS("9"), "name", fromS("Words"));
        doReturn(ScanResponse.builder().items(List.of(deck)).build()).when(db).scan(any(ScanRequest.class));
        assertThatThrownBy(() -> decks.findByUserId(OWNER))
                .isInstanceOf(NullPointerException.class).hasMessage("Deck cardCount is required");
        verify(db, never()).query(any(QueryRequest.class));
    }

    @Test
    void anotherUsersDeckIsSkippedBeforeReadingCardsOrWriting() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        mvc.perform(get("/all-cards/9")).andExpect(status().isUnauthorized());
        mvc.perform(get("/all-cards/9").header("Authorization", token("2")))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "fruit")
                        .param("Back", "apple").header("Authorization", token("2")))
                .andExpect(status().isNotFound());
        var payload = """
                {"DeckID":9,"Back":"apple","Remembered":true}
                """;
        mvc.perform(post("/update-card").contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/update-card").header("Authorization", token("2"))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isNotFound());
        verify(db, never()).getItem(argThat((GetItemRequest req) -> req.tableName().equals("test-cards")));
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void multipartCreationIncrementsTheOwnedDeckAndInsertsTheCardAtomically() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db)
                .transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "fruit")
                        .param("Back", "Äpfel").param("Translations", "{\"de\":\"Apfel\"}")
                        .header("Authorization", token(OWNER)))
                .andExpect(status().isCreated());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var actions = writes.getValue().transactItems();
        assertThat(actions).hasSize(2);
        var increment = actions.getFirst().update();
        assertThat(increment.tableName()).isEqualTo("test-decks");
        assertThat(increment.key()).isEqualTo(Map.of("deckId", fromS("9")));
        assertThat(increment.conditionExpression()).isEqualTo("userId = :owner AND attribute_exists(cardCount) AND attribute_not_exists(deleting)");
        assertThat(increment.updateExpression()).isEqualTo("ADD cardCount :one");
        assertThat(increment.expressionAttributeValues()).containsEntry(":owner", fromS(OWNER))
                .containsEntry(":one", fromN("1"));
        var put = actions.getLast().put();
        assertThat(put.tableName()).isEqualTo("test-cards");
        assertThat(put.conditionExpression()).isEqualTo("attribute_not_exists(deckId)");
        assertThat(put.item()).containsEntry("deckId", fromN("9")).containsEntry("stage", fromN("1"))
                .containsEntry("back", fromS("Äpfel"))
                .containsEntry("translations", fromM(Map.of("de", fromS("Apfel"))));
        verify(db, never()).query(any(QueryRequest.class));
    }

    @Test
    void duplicateIsRejectedByOneConditionalWrite() throws Exception {
        doReturn(deck()).when(db).getItem(any(GetItemRequest.class));
        doThrow(cardConflict()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        mvc.perform(multipart("/flashcards").param("DeckID", "9").param("Front", "beautiful")
                        .param("Back", "schön").header("Authorization", token(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Flashcard with the same back already exists in this deck."));
        verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void concurrentReviewReturnsConflictAndNeverReplacesTheCard() throws Exception {
        doReturn(deck(), GetItemResponse.builder().item(card("Schön")).build())
                .when(db).getItem(any(GetItemRequest.class));
        doThrow(cardConflict()).when(db).transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(post("/update-card").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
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
        assertThat(update.conditionExpression()).isEqualTo("#stage = :old AND lastReviewed = :previous AND attribute_not_exists(deleting)");
        assertThat(update.expressionAttributeValues()).containsEntry(":old", fromN("4"))
                .containsEntry(":next", fromN("5")).containsEntry(":previous", fromN("1234567890"));
        verify(db, never()).query(any(QueryRequest.class));
        verify(db, never()).putItem(any(PutItemRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"Remembered\":false}", "{\"DeckID\":9,\"Remembered\":false}"})
    void reviewsWithoutTheCompositeKeyAreRejectedBeforeReadingOrWriting(String payload) throws Exception {
        mvc.perform(post("/update-card").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                        .content(payload)).andExpect(status().isBadRequest());
        verifyNoInteractions(db);
    }

    @Test
    void reviewUpdatesOnlyTheExactCardAndPreservesOwnershipCheck() throws Exception {
        doReturn(deck(), GetItemResponse.builder().item(card("schön")).build())
                .when(db).getItem(any(GetItemRequest.class));
        doReturn(TransactWriteItemsResponse.builder().build()).when(db)
                .transactWriteItems(any(TransactWriteItemsRequest.class));

        mvc.perform(post("/update-card").header("Authorization", token(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"DeckID":9,"Back":"schön","Remembered":false}
                                """))
                .andExpect(status().isOk());

        var writes = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(db).transactWriteItems(writes.capture());
        var actions = writes.getValue().transactItems();
        assertThat(actions.getFirst().conditionCheck().key()).isEqualTo(Map.of("deckId", fromS("9")));
        assertThat(actions.getFirst().conditionCheck().expressionAttributeValues()).containsValue(fromS(OWNER));
        var update = actions.getLast().update();
        assertThat(update.key()).isEqualTo(Map.of("deckId", fromN("9"), "back", fromS("schön")));
        assertThat(update.expressionAttributeValues()).containsEntry(":next", fromN("3"));
        verify(db, never()).scan(any(ScanRequest.class));
        verify(db, never()).query(any(QueryRequest.class));
    }
}
