package com.flashcardgroup.flashcard_backend.model;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

public class Flashcard {
    private Integer deckId;
    private String front;
    private String back;
    private Long lastReviewed;
    private Integer stage;
    private String metadata;
    private String example;
    private String occurrenceIndices;
    private String synonyms;
    private String partOfSpeech;
    private String classifiers;
    private String etymology;
    private Map<String, String> translations = new HashMap<>();
    private String imageNo;

    private static final long DAY = 86400;
    private static final Map<Integer, Long> REVIEW_INTERVALS = Map.of(
            1, DAY,     // 1 day
            2, 4L * DAY,     // 4 days
            3, 7L * DAY,     // 7 days
            4, 14L * DAY,    // 14 days
            5, 60L * DAY,    // 60 days
            6, 180L * DAY    // 6 months approx
    );

    public boolean shouldReview() {
        Long interval = REVIEW_INTERVALS.get(this.stage);
        if (interval == null) {
            throw new IllegalStateException("Review interval not found for stage " + this.stage);
        }
        long now = Instant.now().getEpochSecond();
        long nextTime = this.lastReviewed + interval;
        return now >= nextTime;
    }

    // Getters and setters

    public Integer getDeckId() { return deckId; }
    public void setDeckId(Integer deckId) { this.deckId = deckId; }

    public String getFront() { return front; }
    public void setFront(String front) { this.front = front; }

    public String getBack() { return back; }
    public void setBack(String back) { this.back = back; }

    public Long getLastReviewed() { return lastReviewed; }
    public void setLastReviewed(Long lastReviewed) { this.lastReviewed = lastReviewed; }

    public Integer getStage() { return stage; }
    public void setStage(Integer stage) { this.stage = stage; }

    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }

    public String getExample() { return example; }
    public void setExample(String example) { this.example = example; }

    public String getOccurrenceIndices() { return occurrenceIndices; }
    public void setOccurrenceIndices(String occurrenceIndices) { this.occurrenceIndices = occurrenceIndices; }

    public String getSynonyms() { return synonyms; }
    public void setSynonyms(String synonyms) { this.synonyms = synonyms; }

    public String getPartOfSpeech() { return partOfSpeech; }
    public void setPartOfSpeech(String partOfSpeech) { this.partOfSpeech = partOfSpeech; }

    public String getClassifiers() { return classifiers; }
    public void setClassifiers(String classifiers) { this.classifiers = classifiers; }

    public String getEtymology() { return etymology; }
    public void setEtymology(String etymology) { this.etymology = etymology; }

    public Map<String, String> getTranslations() { return translations; }
    public void setTranslations(Map<String, String> translations) {
        this.translations = (translations == null) ? new HashMap<>() : translations;
    }

    public String getImageNo() { return imageNo; }
    public void setImageNo(String imageNo) { this.imageNo = imageNo; }
}
