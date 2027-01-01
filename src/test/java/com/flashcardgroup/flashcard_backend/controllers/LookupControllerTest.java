package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.LookupAssessment;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
import com.flashcardgroup.flashcard_backend.service.DictionaryEvidenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.*;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LookupController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class LookupControllerTest {
    @Autowired private MockMvc mockMvc;
    @MockitoBean private GeminiService geminiService;
    @MockitoBean private DictionaryEvidenceService dictionaries;

    @Test
    void passesContextAndLanguageOptionsToLookup() throws Exception {
        String context = "She sat on the bank of the river.";
        when(geminiService.lookup("bank", "en", List.of("fr"), context)).thenReturn(
                new LookupDTO("river's edge", "bank", "", "", "", "", "", "", Map.of("fr", "rive"), "Old Norse banki"));

        mockMvc.perform(get("/lookup/{word}", "bank").param("context", context)
                        .param("responseLanguage", "en").param("translationLanguages", "fr"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.Front").value("river's edge"))
                .andExpect(jsonPath("$.Etymology").value(""));
        verify(geminiService).lookup("bank", "en", List.of("fr"), context);
    }

    @Test
    void lookupWithoutContextUsesExistingDefaults() throws Exception {
        when(geminiService.lookup("bank", "en", List.of(), null)).thenReturn(
                new LookupDTO("definition", "bank", "", "", "", "", "", "", Map.of(), ""));

        mockMvc.perform(get("/lookup/{word}", "bank"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.Front").value("definition"));
        verify(geminiService).lookup("bank", "en", List.of(), null);
    }

    @Test
    void returnsAssessmentForValidWord() throws Exception {
        var card = new LookupDTO("river edge", "bank", "", "", "", "", "", "", Map.of(), "");
        var evidence = List.of(new DictionaryEvidenceService.Evidence("Dictionary", "https://example.org/bank", "river edge"));
        when(geminiService.detectWordLanguage("bank", null)).thenReturn("en");
        when(dictionaries.find("bank", "en")).thenReturn(evidence);
        when(geminiService.lookupWithEvidence("bank", "en", List.of(), null, "en", evidence)).thenReturn(card);
        when(geminiService.assessLookup("bank", "en", null, card, "en", evidence)).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("valid", null, "A valid word."),
                new LookupAssessment.Confidence("medium", "Several meanings are possible."), true));
        mockMvc.perform(get("/lookup/bank")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Front").value("river edge"))
                .andExpect(jsonPath("$.WordCheck.Status").value("valid"))
                .andExpect(jsonPath("$.Confidence.Level").value("medium"))
                .andExpect(jsonPath("$.Grounding.Status").value("supported"))
                .andExpect(jsonPath("$.Grounding.Sources[0].Url").value("https://example.org/bank"));
    }

    @Test
    void withholdsGeneratedCardForPossibleMisspelling() throws Exception {
        var card = new LookupDTO("to get", "receive", "", "example", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("recieve", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup("recieve", "en", null, card, null, List.of())).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("possible_misspelling", "receive", "Likely typo."), null, false));
        mockMvc.perform(get("/lookup/recieve")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Back").value("recieve"))
                .andExpect(jsonPath("$.Front").value(""))
                .andExpect(jsonPath("$.Example").value(""))
                .andExpect(jsonPath("$.WordCheck.Suggestion").value("receive"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()));
    }

    @Test
    void modelCannotClaimSupportWithoutEvidence() throws Exception {
        var card = new LookupDTO("a box", "алькеж", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("алькеж", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup("алькеж", "en", null, card, null, List.of())).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("valid", null, "Dictionary confirms this."),
                new LookupAssessment.Confidence("high", "Certain."), true));
        mockMvc.perform(get("/lookup/{word}", "алькеж")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Grounding.Status").value("unverified"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()))
                .andExpect(jsonPath("$.WordCheck.Reason").value("Word check is an estimate; the meaning has not been verified against source evidence."));
    }

    @Test
    void rareWordUsesDictionaryEvidenceForGenerationAndAssessment() throws Exception {
        var evidence = List.of(new DictionaryEvidenceService.Evidence("Yavornytsky", "https://uk.wikisource.org/wiki/example", "алькеж: боковая комната"));
        var card = new LookupDTO("side room", "алькеж", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.detectWordLanguage("алькеж", null)).thenReturn("uk");
        when(dictionaries.find("алькеж", "uk")).thenReturn(evidence);
        when(geminiService.lookupWithEvidence("алькеж", "en", List.of(), null, "uk", evidence)).thenReturn(card);
        when(geminiService.assessLookup("алькеж", "en", null, card, "uk", evidence)).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("valid", null, "Recorded word"), new LookupAssessment.Confidence("high", "Supported"), true));
        mockMvc.perform(get("/lookup/{word}", "алькеж")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Front").value("side room"))
                .andExpect(jsonPath("$.Grounding.Status").value("supported"))
                .andExpect(jsonPath("$.WordLanguage.Code").value("uk"))
                .andExpect(jsonPath("$.WordLanguage.Status").value("detected"))
                .andExpect(jsonPath("$.Grounding.Sources[0].Title").value("Yavornytsky"));
        verify(geminiService).lookupWithEvidence("алькеж", "en", List.of(), null, "uk", evidence);
        verify(geminiService).assessLookup("алькеж", "en", null, card, "uk", evidence);
    }

    @Test
    void unsupportedMeaningRemainsUnverifiedEvenWhenSourcesExist() throws Exception {
        var evidence = List.of(new DictionaryEvidenceService.Evidence("Dictionary", "https://example.org/word", "room"));
        var card = new LookupDTO("box", "алькеж", "", "", "", "", "", "", Map.of(), "invented origin");
        when(geminiService.detectWordLanguage("алькеж", null)).thenReturn("uk");
        when(dictionaries.find("алькеж", "uk")).thenReturn(evidence);
        when(geminiService.lookupWithEvidence("алькеж", "en", List.of(), null, "uk", evidence)).thenReturn(card);
        when(geminiService.assessLookup("алькеж", "en", null, card, "uk", evidence)).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("valid", null, "Known"), new LookupAssessment.Confidence("high", "Certain"), false));
        mockMvc.perform(get("/lookup/{word}", "алькеж")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Grounding.Status").value("unverified"))
                .andExpect(jsonPath("$.Grounding.Sources[0].Url").value("https://example.org/word"))
                .andExpect(jsonPath("$.Front").value(""))
                .andExpect(jsonPath("$.Confidence").value(nullValue()))
                .andExpect(jsonPath("$.Etymology").value(""));
    }

    @Test
    void explicitLanguageBypassesDetectionAndInvalidLanguageIsRejected() throws Exception {
        var card = new LookupDTO("poison", "gift", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.lookupWithEvidence("gift", "en", List.of(), null, "de", List.of())).thenReturn(card);
        mockMvc.perform(get("/lookup/gift").param("wordLanguage", "de"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.WordLanguage.Code").value("de"))
                .andExpect(jsonPath("$.WordLanguage.Status").value("selected"));
        verify(geminiService, org.mockito.Mockito.never()).detectWordLanguage("gift", null);
        mockMvc.perform(get("/lookup/gift").param("wordLanguage", "bogus"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownLanguageSkipsDictionaryAndKeepsResultUnverified() throws Exception {
        var card = new LookupDTO("definition", "gift", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("gift", "en", List.of(), null)).thenReturn(card);
        mockMvc.perform(get("/lookup/gift")).andExpect(status().isOk())
                .andExpect(jsonPath("$.WordLanguage.Status").value("unknown"))
                .andExpect(jsonPath("$.Grounding.Status").value("unverified"));
        verify(dictionaries, org.mockito.Mockito.never()).find(anyString(), anyString());
    }

    @Test
    void assessmentFailureLeavesCardButMarksCheckUncertain() throws Exception {
        var card = new LookupDTO("definition", "different", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("word", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup(anyString(), anyString(), isNull(), any(), isNull(), anyList())).thenThrow(new java.io.IOException("failed"));
        mockMvc.perform(get("/lookup/word")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Front").value("definition"))
                .andExpect(jsonPath("$.Back").value("word"))
                .andExpect(jsonPath("$.WordCheck.Status").value("uncertain"))
                .andExpect(jsonPath("$.Grounding.Status").value("unverified"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()));
    }
}
