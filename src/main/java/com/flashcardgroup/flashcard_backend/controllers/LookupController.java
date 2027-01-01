package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.WebLookupResponse;
import com.flashcardgroup.flashcard_backend.dto.LookupResponse;
import com.flashcardgroup.flashcard_backend.service.LanguageCodes;
import com.flashcardgroup.flashcard_backend.service.OpenAIWebLookupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Compatibility route retaining the original flat card response. */
@RestController
@CrossOrigin
public class LookupController {
    private static final Logger logger = LoggerFactory.getLogger(LookupController.class);
    private final OpenAIWebLookupService lookup;

    public LookupController(OpenAIWebLookupService lookup) { this.lookup = lookup; }

    @GetMapping("/lookup/{word}")
    public ResponseEntity<?> lookupWord(@PathVariable String word,
            @RequestParam(value = "responseLanguage", required = false) String responseLanguage,
            @RequestParam(value = "translationLanguages", required = false) List<String> translations,
            @RequestParam(value = "context", required = false) String context,
            @RequestParam(value = "wordLanguage", required = false) String requestedLanguage) {
        boolean selected = requestedLanguage != null && !requestedLanguage.isBlank();
        String language = selected ? LanguageCodes.normalize(requestedLanguage) : null;
        if (word.isBlank() || word.length() > 128 || (selected && language == null)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid word or word language"));
        }
        String response = responseLanguage == null || responseLanguage.isBlank() ? "en" : responseLanguage;
        try {
            var result = lookup.lookup(word, language, response, translations == null ? List.of() : translations, context);
            var check = result.wordCheck();
            boolean valid = check != null && "valid".equals(check.status());
            LookupDTO generated = valid ? result.card() : null;
            LookupDTO card = generated == null ? new LookupDTO("", word, "", "", "", "", "", "", Map.of(), "")
                    : new LookupDTO(generated.Front(), word, generated.Metadata(), generated.Example(), generated.OccurrenceIndices(),
                            generated.Synonyms(), generated.PartOfSpeech(), generated.Classifiers(), generated.Translations(), generated.Etymology());
            var wordCheck = check == null ? new WebLookupResponse.WordCheck("uncertain", null, "Assessment unavailable.") : check;
            var sources = result.parts().stream().flatMap(part -> part.citations().stream())
                    .map(c -> new LookupResponse.Source(c.title(), c.url())).distinct().toList();
            // Citations were returned by search, but a separate source-verification assessment was not performed.
            return ResponseEntity.ok(new LookupResponse(card, wordCheck, null,
                    new LookupResponse.Grounding("unverified", sources),
                    new LookupResponse.WordLanguage(language, selected ? "selected" : "unknown")));
        } catch (IOException | RuntimeException e) {
            logger.warn("Lookup failed: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(502).body(new LookupDTO("Error: lookup provider failed", word,
                    "", "", "", "", "", "", Map.of(), ""));
        }
    }
}
