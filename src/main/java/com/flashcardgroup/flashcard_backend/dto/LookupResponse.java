package com.flashcardgroup.flashcard_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;

public record LookupResponse(@JsonUnwrapped LookupDTO card,
                             @JsonProperty("WordCheck") LookupAssessment.WordCheck wordCheck,
                             @JsonProperty("Confidence") LookupAssessment.Confidence confidence,
                             @JsonProperty("Grounding") Grounding grounding,
                             @JsonProperty("WordLanguage") WordLanguage wordLanguage) {
    public record Grounding(@JsonProperty("Status") String status,
                            @JsonProperty("Sources") List<Source> sources) {}
    public record Source(@JsonProperty("Title") String title, @JsonProperty("Url") String url) {}
    public record WordLanguage(@JsonProperty("Code") String code, @JsonProperty("Status") String status) {}
}
