package com.flashcardgroup.flashcard_backend.service;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Retrieves exact-match source material. Missing or failed lookups are not spelling judgments. */
@Service
@Profile("!test")
public class DictionaryEvidenceService {
    private static final String WIKIDATA = "https://www.wikidata.org/w/api.php";
    private static final String WIKISOURCE = "https://uk.wikisource.org/w/api.php";
    private static final String USER_AGENT = "FlashcardBackend/1.0 (vocabulary lookup; github.com/golikov-daniil/flashcard_backend)";
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json = new ObjectMapper();

    public record Evidence(String title, String url, String text) {}

    public List<Evidence> find(String word, String language) {
        if (word == null || word.isBlank() || word.length() > 128 || language == null || language.isBlank()) return List.of();
        var result = new ArrayList<Evidence>();
        if ("uk".equals(language)) {
            try {
                JsonNode page = get(WIKISOURCE + "?action=parse&prop=text&formatversion=2&format=json&page=" + encode("СУМ (Яворницький)/" + word));
                Evidence source = parseWikisource(word, page);
                if (source != null) result.add(source);
            } catch (IOException | RuntimeException e) { /* Source failures do not establish a spelling error. */ }
        }
        try {
            JsonNode search = get(WIKIDATA + "?action=query&list=search&srnamespace=146&srlimit=5&format=json&srsearch=" + encode(word));
            List<String> ids = lexemeIds(search);
            if (!ids.isEmpty()) {
                JsonNode entities = get(WIKIDATA + "?action=wbgetentities&format=json&ids=" + encode(String.join("|", ids)));
                result.addAll(parseWikidata(word, language, entities));
            }
        } catch (IOException | RuntimeException e) { /* Other evidence may still be usable. */ }
        // Wikidata also contains concepts without a corresponding lexeme entry.
        // Only an exact label in the requested language can serve as relevant evidence.
        if (result.isEmpty()) {
            try {
                JsonNode items = get(WIKIDATA + "?action=wbsearchentities&type=item&limit=5&format=json&language=" +
                        encode(language) + "&uselang=" + encode(language) + "&search=" + encode(word));
                result.addAll(parseWikidataItems(word, language, items));
            } catch (IOException | RuntimeException e) { /* An unavailable source is not a spelling judgment. */ }
        }
        return List.copyOf(result);
    }

    JsonNode get(String url) throws IOException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .header("User-Agent", USER_AGENT).header("Accept", "application/json").GET().build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode() != 200) throw new IOException("Dictionary request failed");
                byte[] bytes = body.readNBytes(1_000_001);
                if (bytes.length > 1_000_000) throw new IOException("Dictionary response too large");
                return json.readTree(bytes);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Dictionary request interrupted", e);
        }
    }

    static Evidence parseWikisource(String word, JsonNode root) throws IOException {
        JsonNode page = root.path("parse");
        if (!page.path("title").asText("").equals("СУМ (Яворницький)/" + word)) return null;
        String html = page.path("text").asText("");
        StringBuilder text = new StringBuilder();
        int[] depth = {0};
        new ParserDelegator().parse(new StringReader(html), new HTMLEditorKit.ParserCallback() {
            @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int pos) {
                if (depth[0] > 0) depth[0]++;
                else if (tag == HTML.Tag.DIV && "prp-pages-output".equals(attributes.getAttribute(HTML.Attribute.CLASS))) depth[0] = 1;
            }
            @Override public void handleEndTag(HTML.Tag tag, int pos) { if (depth[0] > 0) depth[0]--; }
            @Override public void handleText(char[] data, int pos) { if (depth[0] > 0) text.append(data).append(' '); }
        }, true);
        String entry = text.toString().replaceAll("\\s+", " ").trim();
        if (entry.isBlank()) return null;
        return new Evidence("Яворницький: Словник української мови (1920)",
                "https://uk.wikisource.org/wiki/" + encode("СУМ_(Яворницький)/" + word).replace("%2F", "/"),
                entry.substring(0, Math.min(entry.length(), 4000)));
    }

    static List<String> lexemeIds(JsonNode root) {
        var ids = new ArrayList<String>();
        root.path("query").path("search").forEach(item -> {
            String title = item.path("title").asText("");
            if (title.matches("Lexeme:L[0-9]+")) ids.add(title.substring(7));
        });
        return ids;
    }

    static List<Evidence> parseWikidata(String word, String language, JsonNode root) {
        var evidence = new ArrayList<Evidence>();
        root.path("entities").properties().forEach(entry -> {
            String id = entry.getKey();
            JsonNode entity = entry.getValue();
            if (!id.matches("L[0-9]+") || !hasExactForm(entity, word, language)) return;
            var glosses = new ArrayList<String>();
            entity.path("senses").forEach(sense -> sense.path("glosses").properties().forEach(gloss -> {
                String value = gloss.getValue().path("value").asText("").trim();
                if (!value.isBlank() && value.length() <= 500) glosses.add(gloss.getKey() + ": " + value);
            }));
            var languages = new ArrayList<String>();
            entity.path("lemmas").properties().forEach(lemma -> languages.add(lemma.getKey()));
            if (!glosses.isEmpty()) evidence.add(new Evidence("Wikidata " + id,
                    "https://www.wikidata.org/wiki/Lexeme:" + id, "Lemma language: " + String.join(", ", languages)
                    + ". Meanings: " + String.join("; ", glosses.subList(0, Math.min(glosses.size(), 12)))));
        });
        return evidence;
    }

    static List<Evidence> parseWikidataItems(String word, String language, JsonNode root) {
        var evidence = new ArrayList<Evidence>();
        root.path("search").forEach(item -> {
            String id = item.path("id").asText("");
            String label = item.path("label").asText("");
            String description = item.path("description").asText("").trim();
            JsonNode match = item.path("match");
            if (!id.matches("Q[0-9]+") || !word.equals(label) || !word.equals(match.path("text").asText(""))
                    || !"label".equals(match.path("type").asText(""))
                    || !language.equals(match.path("language").asText(""))
                    || description.isBlank() || description.length() > 500) return;
            evidence.add(new Evidence("Wikidata " + id, "https://www.wikidata.org/wiki/" + id,
                    "Wikidata item label (" + language + "): " + label + ". Item description: " + description));
        });
        return evidence;
    }

    private static boolean hasExactForm(JsonNode entity, String word, String language) {
        for (var lemma : entity.path("lemmas").properties()) {
            if (matchesLanguage(lemma.getKey(), language) && word.equals(lemma.getValue().path("value").asText(""))) return true;
        }
        for (var form : entity.path("forms")) {
            for (var representation : form.path("representations").properties()) {
                if (matchesLanguage(representation.getKey(), language) && word.equals(representation.getValue().path("value").asText(""))) return true;
            }
        }
        return false;
    }

    private static boolean matchesLanguage(String tag, String language) {
        return tag.equalsIgnoreCase(language) || tag.toLowerCase(java.util.Locale.ROOT).startsWith(language + "-");
    }

    private static String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }
}
