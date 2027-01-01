package com.flashcardgroup.flashcard_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;

/** Flat response retained for existing /lookup clients. */
public record LookupResponse(@JsonUnwrapped LookupDTO card,
                             @JsonProperty("WordCheck") WebLookupResponse.WordCheck wordCheck,
                             @JsonProperty("Confidence") Confidence confidence,
                             @JsonProperty("Grounding") Grounding grounding,
                             @JsonProperty("WordLanguage") WordLanguage wordLanguage) {
    public record Confidence(@JsonProperty("Level") String level, @JsonProperty("Reason") String reason) {}
    public record Grounding(@JsonProperty("Status") String status, @JsonProperty("Sources") List<Source> sources) {}
    public record Source(@JsonProperty("Title") String title, @JsonProperty("Url") String url) {}
    public record WordLanguage(@JsonProperty("Code") String code, @JsonProperty("Status") String status) {}
}
