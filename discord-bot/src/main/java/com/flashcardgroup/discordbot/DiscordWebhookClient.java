package com.flashcardgroup.discordbot;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class DiscordWebhookClient {
    private final HttpClient http;
    private final ObjectMapper json;
    private final String applicationId;

    public DiscordWebhookClient(HttpClient http, ObjectMapper json, String applicationId) {
        if (!applicationId.matches("[0-9]{1,20}")) {
            throw new IllegalArgumentException("DISCORD_APPLICATION_ID must be a Discord application ID");
        }
        this.http = http;
        this.json = json;
        this.applicationId = applicationId;
    }

    public void editOriginal(String interactionToken, DiscordBot.Message message)
            throws IOException, InterruptedException {
        if (!interactionToken.matches("[A-Za-z0-9._-]{1,512}")) {
            throw new IOException("Invalid Discord interaction token");
        }
        URI endpoint = URI.create("https://discord.com/api/v10/webhooks/" + applicationId
                + "/" + interactionToken + "/messages/@original");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(message)))
                .build();
        int status = send(request);
        if (status == 404) {
            // A fast worker can reach Discord before the deferred response is available to edit.
            Thread.sleep(Duration.ofMillis(250));
            status = send(request);
        }
        if (status < 200 || status >= 300) {
            throw new IOException("Discord response edit failed with HTTP " + status);
        }
    }

    private int send(HttpRequest request) throws IOException, InterruptedException {
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
