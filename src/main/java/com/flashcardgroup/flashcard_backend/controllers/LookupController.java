package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.LookupAssessment;
import com.flashcardgroup.flashcard_backend.dto.LookupResponse;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@CrossOrigin
public class LookupController {

    private static final Logger logger = LoggerFactory.getLogger(LookupController.class);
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
    public ResponseEntity<?> lookupWord(
            @PathVariable String word,
            @RequestParam(value = "responseLanguage", required = false) String responseLang,
            @RequestParam(value = "translationLanguages", required = false) List<String> translateTo,
            @RequestParam(value = "context", required = false) String context
    ) {
        try {
            String respLang = (responseLang == null || responseLang.isBlank()) ? "en" : responseLang;
            List<String> targets = (translateTo == null) ? Collections.emptyList() : translateTo;
            LookupDTO result = geminiService.lookup(word, respLang, targets, context);
            LookupAssessment assessment;
            try {
                assessment = geminiService.assessLookup(word, respLang, context, result);
                if (assessment == null) assessment = LookupAssessment.unavailable();
            } catch (IOException | RuntimeException e) {
                logger.warn("Lookup assessment failed", e);
                assessment = LookupAssessment.unavailable();
            }
            // Never substitute a model-generated spelling for the user's exact input.
            if ("possible_misspelling".equals(assessment.wordCheck().status())) {
                result = new LookupDTO("", word, "", "", "", "", "", "", Map.of(), "");
            } else {
                result = new LookupDTO(result.Front(), word, result.Metadata(), result.Example(),
                        result.OccurrenceIndices(), result.Synonyms(), result.PartOfSpeech(), result.Classifiers(),
                        result.Translations(), result.Etymology());
            }
            return ResponseEntity.ok(new LookupResponse(result, assessment.wordCheck(), assessment.confidence()));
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
