package com.flashcardgroup.flashcard_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

public record LookupResponse(@JsonUnwrapped LookupDTO card,
                             @JsonProperty("WordCheck") LookupAssessment.WordCheck wordCheck,
                             @JsonProperty("Confidence") LookupAssessment.Confidence confidence) {}
