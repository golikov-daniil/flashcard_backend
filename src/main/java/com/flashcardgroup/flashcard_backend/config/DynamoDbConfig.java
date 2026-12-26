package com.flashcardgroup.flashcard_backend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.time.Duration;

@Configuration
@Profile("!test")
public class DynamoDbConfig {
    @Bean
    DynamoDbClient dynamoDbClient(@Value("${aws.dynamodb.region}") String region) {
        return DynamoDbClient.builder()
                .region(Region.of(region))
                .overrideConfiguration(config -> config
                        .apiCallAttemptTimeout(Duration.ofSeconds(4))
                        .apiCallTimeout(Duration.ofSeconds(12)))
                .build();
    }
}
