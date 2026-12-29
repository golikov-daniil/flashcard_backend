package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordBot;
import com.flashcardgroup.discordbot.DiscordFlashcards;
import com.flashcardgroup.discordbot.DiscordSignature;
import com.flashcardgroup.discordbot.DiscordWebhookClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "discord.enabled", havingValue = "true")
class DiscordConfiguration {
    @Bean
    DiscordBot discordBot(DiscordFlashcards flashcards, @Value("${discord.public-base-url}") URI publicBaseUrl) {
        return new DiscordBot(flashcards, publicBaseUrl);
    }

    @Bean
    DiscordSignature discordSignature(@Value("${discord.public-key}") String publicKey) {
        return new DiscordSignature(publicKey, Clock.systemUTC());
    }

    @Bean
    DiscordWebhookClient discordWebhookClient(ObjectMapper json, @Value("${discord.application-id}") String id) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        return new DiscordWebhookClient(http, json, id);
    }

    @Bean
    ThreadPoolTaskExecutor discordExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("discord-");
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(16);
        return executor;
    }
}
