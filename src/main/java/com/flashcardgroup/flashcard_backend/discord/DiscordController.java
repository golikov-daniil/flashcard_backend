package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordBot;
import com.flashcardgroup.discordbot.DiscordSignature;
import com.flashcardgroup.discordbot.DiscordWebhookClient;
import com.flashcardgroup.flashcard_backend.repo.DiscordRepository;
import com.flashcardgroup.flashcard_backend.security.SignedInUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/discord")
@ConditionalOnProperty(name = "discord.enabled", havingValue = "true")
class DiscordController {
    private static final Logger logger = LoggerFactory.getLogger(DiscordController.class);
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private final ObjectMapper json;
    private final DiscordSignature signature;
    private final DiscordBot bot;
    private final DiscordWebhookClient webhook;
    private final DiscordRepository repository;
    private final TaskExecutor executor;
    private final String applicationId;

    DiscordController(ObjectMapper json, DiscordSignature signature, DiscordBot bot, DiscordWebhookClient webhook,
                      DiscordRepository repository, @Qualifier("discordExecutor") TaskExecutor executor,
                      @Value("${discord.application-id}") String applicationId) {
        this.json = json;
        this.signature = signature;
        this.bot = bot;
        this.webhook = webhook;
        this.repository = repository;
        this.executor = executor;
        this.applicationId = applicationId;
    }

    @PostMapping(value = "/interactions", consumes = MediaType.APPLICATION_JSON_VALUE)
    void interaction(HttpServletRequest request, HttpServletResponse response) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            response.setStatus(413);
            return;
        }
        if (!signature.verifies(request.getHeader("X-Signature-Timestamp"),
                request.getHeader("X-Signature-Ed25519"), body)) {
            response.setStatus(401);
            return;
        }

        JsonNode payload;
        try {
            payload = json.readTree(body);
        } catch (JacksonException e) {
            response.setStatus(400);
            return;
        }
        int type = payload.path("type").asInt();
        if (type == 1) {
            acknowledge(response, Map.of("type", 1));
            return;
        }
        String token = payload.path("token").asString("");
        if ((type != 2 && type != 3) || !applicationId.equals(payload.path("application_id").asString())
                || !token.matches("[A-Za-z0-9._-]{1,512}")) {
            response.setStatus(400);
            return;
        }

        // Discord needs the acknowledgement before the lookup or any DynamoDB call.
        if (DiscordBot.updatesOriginalMessage(payload)) {
            acknowledge(response, Map.of("type", 6));
        } else {
            acknowledge(response, Map.of("type", 5, "data", Map.of("flags", 64)));
        }
        try {
            executor.execute(() -> process(payload, token));
        } catch (TaskRejectedException e) {
            editReply(token, DiscordBot.Message.text("Flashcard is busy. Try again in a moment."));
        }
    }

    @GetMapping("/connect")
    ResponseEntity<ClassPathResource> connectPage() {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML)
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; "
                        + "connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
                .body(new ClassPathResource("discord/connect.html"));
    }

    @GetMapping("/connect.js")
    ResponseEntity<ClassPathResource> connectScript() {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/javascript"))
                .body(new ClassPathResource("discord/connect.js"));
    }

    @PostMapping(value = "/link-code", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, String>> linkCode(@AuthenticationPrincipal SignedInUser user,
                                                @RequestBody LinkRequest request) {
        if (request.discordUserId() == null || !request.discordUserId().matches("[0-9]{1,20}")
                || request.challenge() == null || !request.challenge().matches("[a-f0-9]{32}")) {
            return ResponseEntity.badRequest().build();
        }
        return repository.issueCode(request.discordUserId(), request.challenge(), user.userId())
                .map(code -> ResponseEntity.ok().header("Cache-Control", "no-store").body(Map.of("code", code)))
                .orElseGet(() -> ResponseEntity.status(410).header("Cache-Control", "no-store").build());
    }

    record LinkRequest(String discordUserId, String challenge) {}

    private void acknowledge(HttpServletResponse response, Map<String, ?> message) throws IOException {
        byte[] bytes = json.writeValueAsBytes(message);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
    }

    private void process(JsonNode interaction, String token) {
        DiscordBot.Message reply;
        try {
            reply = bot.reply(interaction);
        } catch (IOException | RuntimeException e) {
            logger.warn("Discord interaction processing failed ({})", e.getClass().getSimpleName());
            reply = DiscordBot.Message.text("Flashcard could not complete that request. Try again in a moment.");
        }
        editReply(token, reply);
    }

    private void editReply(String token, DiscordBot.Message reply) {
        try {
            webhook.editOriginal(token, reply);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            // Never log request URLs or payloads, which can contain interaction and link tokens.
            logger.warn("Discord reply delivery failed ({})", e.getClass().getSimpleName());
        }
    }
}
