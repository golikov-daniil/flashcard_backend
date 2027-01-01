package com.flashcardgroup.flashcard_backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Search evidence and an optional card preview; the lookup itself never saves a card. */
public record WebLookupResponse(@JsonProperty("Status") String status,
                                @JsonProperty("Parts") List<Part> parts,
                                @JsonProperty("WordCheck") WordCheck wordCheck,
                                @JsonProperty("Card") LookupDTO card) {
    public record Part(@JsonProperty("Text") String text, @JsonProperty("Citations") List<Citation> citations) {}
    public record Citation(@JsonProperty("Title") String title, @JsonProperty("Url") String url,
                           @JsonProperty("Start") int start, @JsonProperty("End") int end) {}
    public record WordCheck(@JsonProperty("Status") String status, @JsonProperty("Suggestion") String suggestion,
                            @JsonProperty("Reason") String reason) {}
}
