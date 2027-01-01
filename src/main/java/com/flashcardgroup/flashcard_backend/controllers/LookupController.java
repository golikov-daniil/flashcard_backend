package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.LookupAssessment;
import com.flashcardgroup.flashcard_backend.dto.LookupResponse;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import com.flashcardgroup.flashcard_backend.service.DictionaryEvidenceService;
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
    private final DictionaryEvidenceService dictionaries;

    public LookupController(GeminiService geminiService, DictionaryEvidenceService dictionaries) {
        this.geminiService = geminiService;
        this.dictionaries = dictionaries;
    }

    /**
     * Endpoint to lookup a word and get its meaning, etymology, translation, and cognates.
     * Accepts optional context and query parameters to control the response and translation languages.
     *
     * @param word the word to look up (path variable)
     * @param responseLang optional language code for the meaning/etymology response (default: "en")
     * @param translateTo optional list of language codes to translate the word to (order preserved)
     * @param context optional sentence containing the word
     * @param requestedLanguage optional ISO 639-1 word language; otherwise estimated from word and context
     * @return ResponseEntity containing LookupDTO with word information
     */
    @GetMapping("/lookup/{word}")
    public ResponseEntity<?> lookupWord(
            @PathVariable String word,
            @RequestParam(value = "responseLanguage", required = false) String responseLang,
            @RequestParam(value = "translationLanguages", required = false) List<String> translateTo,
            @RequestParam(value = "context", required = false) String context,
            @RequestParam(value = "wordLanguage", required = false) String requestedLanguage
    ) {
        try {
            String respLang = (responseLang == null || responseLang.isBlank()) ? "en" : responseLang;
            List<String> targets = (translateTo == null) ? Collections.emptyList() : translateTo;
            boolean selected = requestedLanguage != null && !requestedLanguage.isBlank();
            String language = selected ? GeminiService.normalizeLanguage(requestedLanguage) : null;
            if (selected && language == null) {
                return ResponseEntity.badRequest().body(Map.of("message", "Invalid word language code"));
            }
            if (!selected) {
                try {
                    language = geminiService.detectWordLanguage(word, context);
                    language = GeminiService.normalizeLanguage(language);
                } catch (IOException | RuntimeException e) {
                    logger.warn("Word language detection failed", e);
                }
            }
            var evidence = language == null ? List.<DictionaryEvidenceService.Evidence>of() : dictionaries.find(word, language);
            if (evidence == null) evidence = List.of();
            LookupDTO result = language == null ? geminiService.lookup(word, respLang, targets, context)
                    : geminiService.lookupWithEvidence(word, respLang, targets, context, language, evidence);
            LookupAssessment assessment;
            try {
                assessment = geminiService.assessLookup(word, respLang, context, result, language, evidence);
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
                        result.Translations(), "");
            }
            boolean supported = !evidence.isEmpty() && assessment.supported()
                    && "valid".equals(assessment.wordCheck().status());
            // A contradicted or unsupported generated meaning must not be presented as a usable card.
            if (!evidence.isEmpty() && !supported && "valid".equals(assessment.wordCheck().status())) {
                result = new LookupDTO("", word, "", "", "", "", "", "", Map.of(), "");
            }
            var check = assessment.wordCheck();
            if (!supported && !"Assessment unavailable.".equals(check.reason())) {
                check = new LookupAssessment.WordCheck(check.status(), check.suggestion(),
                        "Word check is an estimate; the meaning has not been verified against source evidence.");
            }
            var sources = evidence.stream().map(item -> new LookupResponse.Source(item.title(), item.url())).toList();
            return ResponseEntity.ok(new LookupResponse(result, check, supported ? assessment.confidence() : null,
                    new LookupResponse.Grounding(supported ? "supported" : "unverified", sources),
                    new LookupResponse.WordLanguage(language, selected ? "selected" : language == null ? "unknown" : "detected")));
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
