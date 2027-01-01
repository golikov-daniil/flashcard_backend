package com.flashcardgroup.flashcard_backend.controllers;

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
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(WebLookupController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class WebLookupControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean OpenAIWebLookupService lookup;

    @Test
    void returnsGroundedResultAndForwardsLookupOptions() throws Exception {
        var response = new WebLookupResponse("cited", List.of(new WebLookupResponse.Part("Meaning and origin", List.of(new WebLookupResponse.Citation("Dictionary", "https://example.org/word", 0, 7)))), new WebLookupResponse.WordCheck("valid", null, "Found"), new com.flashcardgroup.flashcard_backend.dto.LookupDTO("boat", "шаланда", "", "", "", "", "", "", java.util.Map.of(), ""));
        when(lookup.lookup("шаланда", "uk", "en", List.of("ru"), "At the port")).thenReturn(response);
        mvc.perform(get("/lookup-web/{word}", "шаланда").param("wordLanguage", "uk").param("responseLanguage", "en")
                        .param("translationLanguages", "ru").param("context", "At the port"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.Parts[0].Text").value("Meaning and origin"))
                .andExpect(jsonPath("$.Parts[0].Citations[0].Url").value("https://example.org/word"))
                .andExpect(jsonPath("$.Status").value("cited"))
                .andExpect(jsonPath("$.WordCheck.Status").value("valid"))
                .andExpect(jsonPath("$.Card.Front").value("boat"));
        verify(lookup).lookup("шаланда", "uk", "en", List.of("ru"), "At the port");
    }

    @Test
    void rejectsInvalidLanguageAndReportsProviderFailure() throws Exception {
        mvc.perform(get("/lookup-web/word").param("wordLanguage", "bogus")).andExpect(status().isBadRequest());
        verifyNoInteractions(lookup);
        when(lookup.lookup("word", null, "en", List.of(), null)).thenThrow(new java.io.IOException("provider failure"));
        mvc.perform(get("/lookup-web/word")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Web lookup is unavailable. Please try again."));
    }
}
