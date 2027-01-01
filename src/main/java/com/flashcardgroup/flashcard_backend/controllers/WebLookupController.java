package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.service.LanguageCodes;
import com.flashcardgroup.flashcard_backend.service.OpenAIWebLookupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
public class WebLookupController {
    private static final Logger logger = LoggerFactory.getLogger(WebLookupController.class);
    private final OpenAIWebLookupService lookup;

    public WebLookupController(OpenAIWebLookupService lookup) { this.lookup = lookup; }

    @GetMapping("/lookup-web/{word}")
    public ResponseEntity<?> lookup(@PathVariable String word,
                                    @RequestParam(value = "wordLanguage", required = false) String wordLanguage,
                                    @RequestParam(value = "responseLanguage", defaultValue = "en") String responseLanguage,
                                    @RequestParam(value = "translationLanguages", required = false) List<String> translations,
                                    @RequestParam(value = "context", required = false) String context) {
        String language = wordLanguage == null || wordLanguage.isBlank() ? null : LanguageCodes.normalize(wordLanguage);
        if (word.isBlank() || word.length() > 128 || (wordLanguage != null && !wordLanguage.isBlank() && language == null)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid word or word language"));
        }
        try {
            return ResponseEntity.ok(lookup.lookup(word, language, responseLanguage,
                    translations == null ? List.of() : translations, context));
        } catch (IOException | RuntimeException e) {
            logger.warn("Web lookup failed: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(502).body(Map.of("message", "Web lookup is unavailable. Please try again."));
        }
    }
}
