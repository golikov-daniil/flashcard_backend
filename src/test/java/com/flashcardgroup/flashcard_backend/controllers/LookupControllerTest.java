package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.LookupAssessment;
import com.flashcardgroup.flashcard_backend.service.GeminiService;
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

    @Test
    void passesContextAndLanguageOptionsToLookup() throws Exception {
        String context = "She sat on the bank of the river.";
        when(geminiService.lookup("bank", "en", List.of("fr"), context)).thenReturn(
                new LookupDTO("river's edge", "bank", "", "", "", "", "", "", Map.of("fr", "rive"), "Old Norse banki"));

        mockMvc.perform(get("/lookup/{word}", "bank").param("context", context)
                        .param("responseLanguage", "en").param("translationLanguages", "fr"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.Front").value("river's edge"))
                .andExpect(jsonPath("$.Etymology").value("Old Norse banki"));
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
        when(geminiService.lookup("bank", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup("bank", "en", null, card)).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("valid", null, "A valid word."),
                new LookupAssessment.Confidence("medium", "Several meanings are possible.")));
        mockMvc.perform(get("/lookup/bank")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Front").value("river edge"))
                .andExpect(jsonPath("$.WordCheck.Status").value("valid"))
                .andExpect(jsonPath("$.Confidence.Level").value("medium"));
    }

    @Test
    void withholdsGeneratedCardForPossibleMisspelling() throws Exception {
        var card = new LookupDTO("to get", "receive", "", "example", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("recieve", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup("recieve", "en", null, card)).thenReturn(new LookupAssessment(
                new LookupAssessment.WordCheck("possible_misspelling", "receive", "Likely typo."), null));
        mockMvc.perform(get("/lookup/recieve")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Back").value("recieve"))
                .andExpect(jsonPath("$.Front").value(""))
                .andExpect(jsonPath("$.Example").value(""))
                .andExpect(jsonPath("$.WordCheck.Suggestion").value("receive"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()));
    }

    @Test
    void assessmentFailureLeavesCardButMarksCheckUncertain() throws Exception {
        var card = new LookupDTO("definition", "different", "", "", "", "", "", "", Map.of(), "");
        when(geminiService.lookup("word", "en", List.of(), null)).thenReturn(card);
        when(geminiService.assessLookup(anyString(), anyString(), isNull(), any())).thenThrow(new java.io.IOException("failed"));
        mockMvc.perform(get("/lookup/word")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Front").value("definition"))
                .andExpect(jsonPath("$.Back").value("word"))
                .andExpect(jsonPath("$.WordCheck.Status").value("uncertain"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()));
    }
}
