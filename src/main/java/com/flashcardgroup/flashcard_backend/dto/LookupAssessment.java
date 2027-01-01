package com.flashcardgroup.flashcard_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record LookupAssessment(
        @JsonProperty("WordCheck") WordCheck wordCheck,
        @JsonProperty("Confidence") Confidence confidence,
        boolean supported
) {
    public record WordCheck(@JsonProperty("Status") String status,
                            @JsonProperty("Suggestion") String suggestion,
                            @JsonProperty("Reason") String reason) {}

    public record Confidence(@JsonProperty("Level") String level,
                             @JsonProperty("Reason") String reason) {}

    public static LookupAssessment unavailable() {
        return new LookupAssessment(new WordCheck("uncertain", null, "Assessment unavailable."), null, false);
    }
}
