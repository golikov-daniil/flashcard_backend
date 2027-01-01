package com.flashcardgroup.flashcard_backend.service;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import tools.jackson.databind.ObjectMapper;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAIWebLookupServiceTest {
    @Test
    void springCanCreateServiceWithDefaultModel() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(OpenAIWebLookupService.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("local-test"))
                .withPropertyValues("openai.api.key=test-key")
                .run(context -> assertThat(context).hasSingleBean(OpenAIWebLookupService.class));
    }

    @Test
    void sendsReadOnlySearchWithExactInputAndSpellingGuard() throws Exception {
        var client = mock(HttpClient.class);
        @SuppressWarnings("unchecked") HttpResponse<String> providerResponse = mock(HttpResponse.class);
        when(providerResponse.statusCode()).thenReturn(200);
        when(providerResponse.body()).thenReturn("""
                {"status":"completed","output":[{"type":"web_search_call","status":"completed"},
                {"type":"message","content":[{"type":"output_text","text":"Unverified.","annotations":[]}]}]}
                """);
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(providerResponse).thenThrow(new IOException("preview unavailable"));
        var service = new OpenAIWebLookupService("test-key", "gpt-6.1-terra", client);

        var result = service.lookup("recieve", "en", "uk", List.of("fr"), "context");
        assertThat(result.status()).isEqualTo("unverified");
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).send(request.capture(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
        var captured = new CompletableFuture<String>();
        var bytes = new java.io.ByteArrayOutputStream();
        request.getAllValues().getFirst().bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer buffer) { byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk); }
            public void onError(Throwable error) { captured.completeExceptionally(error); }
            public void onComplete() { captured.complete(bytes.toString(StandardCharsets.UTF_8)); }
        });
        var body = new ObjectMapper().readTree(captured.get());
        assertThat(body.path("model").asText()).isEqualTo("gpt-6.1-terra");
        assertThat(body.path("store").asBoolean()).isFalse();
        assertThat(body.path("tools").get(0).path("type").asText()).isEqualTo("web_search");
        assertThat(body.path("tool_choice").asText()).isEqualTo("required");
        assertThat(body.path("input").asText()).contains("recieve", "wordLanguage", "responseLanguage", "context",
                "principal distinct documented senses", "then stop", "Do not provide meanings");
    }

    private String responseFor(String jsonText) throws Exception {
        return new ObjectMapper().writeValueAsString(java.util.Map.of("status", "completed", "output", List.of(
                java.util.Map.of("type", "message", "content", List.of(java.util.Map.of("type", "output_text", "text", jsonText))))));
    }

    @Test
    void cardPreviewPreservesRequestedFieldsAndExactWord() throws Exception {
        var answer = new com.flashcardgroup.flashcard_backend.dto.WebLookupResponse("cited", List.of(), null, null);
        var result = OpenAIWebLookupService.parseCardPreview(answer, "шаланда", List.of("ru"), responseFor("""
                {"Status":"valid","Suggestion":"","Reason":"Found","Front":"A barge; a fishing boat",
                 "Example":"У порту стояла шаланда.","Synonyms":"баржа","Etymology":"French chaland",
                 "PartOfSpeech":"noun","Classifiers":"nautical",
                 "Translations":[{"Language":"ru","Value":"шаланда"},{"Language":"de","Value":"Barke"}]}
                """));
        assertThat(result.card().Back()).isEqualTo("шаланда");
        assertThat(result.card().Front()).contains("barge", "fishing boat");
        assertThat(result.card().OccurrenceIndices()).isEqualTo("3");
        assertThat(result.card().Translations()).containsOnlyKeys("ru");
        assertThat(result.card().Etymology()).isEqualTo("French chaland");
    }

    @Test
    void possibleMisspellingNeverExposesCardEvenIfModelReturnedFields() throws Exception {
        var answer = new com.flashcardgroup.flashcard_backend.dto.WebLookupResponse("cited", List.of(), null, null);
        var result = OpenAIWebLookupService.parseCardPreview(answer, "recieve", List.of(), responseFor("""
                {"Status":"possible_misspelling","Suggestion":"receive","Reason":"Likely typo","Front":"to get",
                 "Example":"I recieve it.","Synonyms":"","Etymology":"","PartOfSpeech":"verb",
                 "Classifiers":"","Translations":[]}
                """));
        assertThat(result.card()).isNull();
        assertThat(result.wordCheck().suggestion()).isEqualTo("receive");
    }

    @Test
    void doesNotSaveExampleWithoutExactWord() {
        assertThat(OpenAIWebLookupService.occurrenceIndices("We receive it.", "recieve")).isEmpty();
        assertThat(OpenAIWebLookupService.occurrenceIndices("We look up words.", "look up")).isEqualTo("1,2");
    }

    @Test
    void preservesCitationsAlongsideTheirText() throws Exception {
        var result = OpenAIWebLookupService.parse("""
                {"status":"completed","output":[{"type":"web_search_call","status":"completed"},
                {"type":"message","content":[{"type":"output_text","text":"Алькеж: room.","annotations":[
                {"type":"url_citation","start_index":0,"end_index":6,"title":"Dictionary","url":"https://example.org/word"},
                {"type":"url_citation","start_index":0,"end_index":6,"title":"Unsafe","url":"javascript:alert(1)"}]}]}]}
                """);
        assertThat(result.status()).isEqualTo("cited");
        assertThat(result.parts()).singleElement().satisfies(part -> {
            assertThat(part.text()).isEqualTo("Алькеж: room.");
            assertThat(part.citations()).singleElement().satisfies(c -> assertThat(c.url()).isEqualTo("https://example.org/word"));
        });
    }

    @Test
    void marksSearchWithoutUsableCitationsUnverified() throws Exception {
        var result = OpenAIWebLookupService.parse("""
                {"status":"completed","output":[{"type":"web_search_call","status":"completed"},
                {"type":"message","content":[{"type":"output_text","text":"Possibly a word.","annotations":[]}]}]}
                """);
        assertThat(result.status()).isEqualTo("unverified");
    }

    @Test
    void rejectsMissingSearchAndIncompleteResponses() {
        assertThatThrownBy(() -> OpenAIWebLookupService.parse("""
                {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Guess"}]}]}
                """)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> OpenAIWebLookupService.parse("""
                {"status":"incomplete","output":[]}
                """)).isInstanceOf(IOException.class);
    }
}
