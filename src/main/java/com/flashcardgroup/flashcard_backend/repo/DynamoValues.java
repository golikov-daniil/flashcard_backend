package com.flashcardgroup.flashcard_backend.repo;

import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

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

    // DynamoDB returns one cancellation reason per transaction action, in request order.
    static boolean failedCondition(TransactionCanceledException e, int position) {
        return e.cancellationReasons().size() > position
                && "ConditionalCheckFailed".equals(e.cancellationReasons().get(position).code());
    }
}
