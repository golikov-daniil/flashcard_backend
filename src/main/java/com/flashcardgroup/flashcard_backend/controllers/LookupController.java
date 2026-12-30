package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@CrossOrigin
public class LookupController {

    private final GeminiService geminiService;

    public LookupController(GeminiService geminiService) {
        this.geminiService = geminiService;
    }

    /**
     * Endpoint to lookup a word and get its meaning, etymology, translation, and cognates.
     * Accepts optional context and query parameters to control the response and translation languages.
     *
     * @param word the word to look up (path variable)
     * @param responseLang optional language code for the meaning/etymology response (default: "en")
     * @param translateTo optional list of language codes to translate the word to (order preserved)
     * @param context optional sentence containing the word
     * @return ResponseEntity containing LookupDTO with word information
     */
    @GetMapping("/lookup/{word}")
    public ResponseEntity<LookupDTO> lookupWord(
            @PathVariable String word,
            @RequestParam(value = "responseLanguage", required = false) String responseLang,
            @RequestParam(value = "translationLanguages", required = false) List<String> translateTo,
            @RequestParam(value = "context", required = false) String context
    ) {
        try {
            String respLang = (responseLang == null || responseLang.isBlank()) ? "en" : responseLang;
            List<String> targets = (translateTo == null) ? Collections.emptyList() : translateTo;
            LookupDTO result = geminiService.lookup(word, respLang, targets, context);
            return ResponseEntity.ok(result);
        } catch (RuntimeException e) {
            return ResponseEntity.status(502).body(
                    new LookupDTO(
                            "Error: lookup provider failed - " + e.getMessage(),
                            word,
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            Map.of(), ""
                    )
            );
        } catch (IOException e) {
            return ResponseEntity.status(500).body(
                new LookupDTO(
                         "Error: " + e.getMessage(),
                         word,
                         "",
                         "",
                         "",
                         "",
                         "",
                         "",
                         Map.of(), ""
                 )
            );
        }
    }
}
