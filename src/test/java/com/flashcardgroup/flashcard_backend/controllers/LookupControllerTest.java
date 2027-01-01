package com.flashcardgroup.flashcard_backend.controllers;

import com.flashcardgroup.flashcard_backend.dto.LookupDTO;
import com.flashcardgroup.flashcard_backend.dto.WebLookupResponse;
import com.flashcardgroup.flashcard_backend.service.OpenAIWebLookupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import java.util.Map;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(LookupController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class LookupControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean OpenAIWebLookupService lookup;

    @Test
    void retainsFlatFieldsAndForwardsOptionsToOpenAI() throws Exception {
        var card = new LookupDTO("river edge", "different generated word", "", "The bank is steep.", "1", "shore", "noun", "", Map.of("fr", "rive"), "Old Norse");
        var result = new WebLookupResponse("cited", List.of(new WebLookupResponse.Part("A source", List.of(
                new WebLookupResponse.Citation("Dictionary", "https://example.org/bank", 0, 8)))),
                new WebLookupResponse.WordCheck("valid", null, "Found"), card);
        when(lookup.lookup("bank", "en", "uk", List.of("fr"), "river bank")).thenReturn(result);
        mvc.perform(get("/lookup/bank").param("wordLanguage", "en").param("responseLanguage", "uk")
                        .param("translationLanguages", "fr").param("context", "river bank"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.Front").value("river edge"))
                .andExpect(jsonPath("$.Back").value("bank")).andExpect(jsonPath("$.Etymology").value("Old Norse"))
                .andExpect(jsonPath("$.Translations.fr").value("rive"))
                .andExpect(jsonPath("$.WordCheck.Status").value("valid"))
                .andExpect(jsonPath("$.Confidence").value(nullValue()))
                .andExpect(jsonPath("$.Grounding.Status").value("unverified"))
                .andExpect(jsonPath("$.Grounding.Sources[0].Url").value("https://example.org/bank"))
                .andExpect(jsonPath("$.WordLanguage.Status").value("selected"));
        verify(lookup).lookup("bank", "en", "uk", List.of("fr"), "river bank");
    }

    @Test
    void blocksMisspelledCardAndPreservesWarning() throws Exception {
        var result = new WebLookupResponse("cited", List.of(),
                new WebLookupResponse.WordCheck("possible_misspelling", "receive", "Likely typo"), null);
        when(lookup.lookup("recieve", null, "en", List.of(), null)).thenReturn(result);
        mvc.perform(get("/lookup/recieve")).andExpect(status().isOk())
                .andExpect(jsonPath("$.Back").value("recieve")).andExpect(jsonPath("$.Front").value(""))
                .andExpect(jsonPath("$.WordCheck.Suggestion").value("receive"));
    }

    @Test
    void validatesLanguageAndReportsProviderFailure() throws Exception {
        mvc.perform(get("/lookup/bank").param("wordLanguage", "bogus")).andExpect(status().isBadRequest());
        verifyNoInteractions(lookup);
        when(lookup.lookup("bank", null, "en", List.of(), null)).thenThrow(new java.io.IOException("failure"));
        mvc.perform(get("/lookup/bank")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.Front").value("Error: lookup provider failed"));
    }
}
