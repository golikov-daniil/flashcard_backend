package com.flashcardgroup.flashcard_backend.repo;

import com.flashcardgroup.flashcard_backend.model.Flashcard;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.util.HashMap;
import java.util.Map;

import static com.flashcardgroup.flashcard_backend.repo.DynamoValues.*;

final class FlashcardItem {
    private FlashcardItem() {}

    static Flashcard read(Map<String, AttributeValue> item) {
        var card = new Flashcard();
        card.setDeckId(Integer.valueOf(item.get("deckId").n()));
        card.setFront(item.get("front").s());
        card.setBack(item.get("back").s());
        card.setLastReviewed(Long.valueOf(item.get("lastReviewed").n()));
        card.setStage(Integer.valueOf(item.get("stage").n()));
        card.setMetadata(optionalText(item, "metadata"));
        card.setExample(optionalText(item, "example"));
        card.setOccurrenceIndices(optionalText(item, "occurrenceIndices"));
        card.setSynonyms(optionalText(item, "synonyms"));
        card.setPartOfSpeech(optionalText(item, "partOfSpeech"));
        card.setClassifiers(optionalText(item, "classifiers"));
        card.setEtymology(optionalText(item, "etymology"));
        card.setImageNo(optionalText(item, "imageNo"));
        if (item.containsKey("translations")) {
            item.get("translations").m().forEach((lang, value) -> card.getTranslations().put(lang, value.s()));
        }
        return card;
    }

    static Map<String, AttributeValue> write(Flashcard card) {
        var item = new HashMap<String, AttributeValue>();
        item.put("deckId", number(card.getDeckId()));
        item.put("front", text(card.getFront()));
        item.put("back", text(card.getBack()));
        item.put("lastReviewed", number(card.getLastReviewed()));
        item.put("stage", number(card.getStage()));
        item.put("metadata", text(card.getMetadata()));
        item.put("example", text(card.getExample()));
        item.put("occurrenceIndices", text(card.getOccurrenceIndices()));
        item.put("synonyms", text(card.getSynonyms()));
        item.put("partOfSpeech", text(card.getPartOfSpeech()));
        item.put("classifiers", text(card.getClassifiers()));
        if (card.getEtymology() != null && !card.getEtymology().isBlank()) {
            item.put("etymology", text(card.getEtymology()));
        }
        item.put("imageNo", text(card.getImageNo()));
        var translations = new HashMap<String, AttributeValue>();
        card.getTranslations().forEach((lang, value) -> translations.put(lang, text(value)));
        item.put("translations", AttributeValue.fromM(translations));
        return item;
    }
}
