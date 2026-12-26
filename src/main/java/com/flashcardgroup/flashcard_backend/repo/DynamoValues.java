package com.flashcardgroup.flashcard_backend.repo;

import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

final class DynamoValues {
    private DynamoValues() {}

    static AttributeValue text(String value) {
        return value == null ? AttributeValue.fromNul(true) : AttributeValue.fromS(value);
    }

    static AttributeValue number(Number value) {
        return AttributeValue.fromN(value.toString());
    }

    static String optionalText(Map<String, AttributeValue> item, String key) {
        AttributeValue attribute = item.get(key);
        return attribute == null ? null : attribute.s();
    }

    // Only usernames and email addresses are compared ignoring case and accents.
    static String comparisonKey(String value) {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
    }
}
