package com.flashcardgroup.flashcard_backend.discord;

import com.flashcardgroup.discordbot.DiscordBot;
import com.flashcardgroup.discordbot.DiscordFlashcards;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DiscordPaginationTest {
    @Test
    void longCardAndAllSourceLinksRemainAvailableWithinMessageLimits() throws Exception {
        String id = "b".repeat(32), user = "456";
        String first = "https://example.org/" + "a".repeat(850);
        String second = "https://example.org/wiki/(sample)" + "b".repeat(850);
        var cards = mock(DiscordFlashcards.class);
        var preview = new DiscordFlashcards.Preview(id, "word", "A".repeat(2500) + "END-DEFINITION",
                "Example with word.", "related", "noun", Map.of("fr", "mot"), "E".repeat(800) + "END-ETYMOLOGY", true,
                List.of(first, second), List.of(new DiscordFlashcards.DeckChoice(3, "Deck")));
        when(cards.preview(user, id)).thenReturn(Optional.of(preview));
        var bot = new DiscordBot(cards, URI.create("https://example.org"));
        var json = new ObjectMapper();
        String action = "page:" + id + ":0";
        var text = new StringBuilder();
        int visited = 0;
        while (action != null && visited++ < 15) {
            var interaction = json.valueToTree(Map.of("type", 3, "user", Map.of("id", user),
                    "data", Map.of("custom_id", action)));
            var message = bot.reply(interaction);
            assertThat(message.content().length()).isLessThanOrEqualTo(2000);
            text.append(message.content());
            action = null;
            var rows = json.valueToTree(message).path("components");
            for (var row : rows) for (var button : row.path("components")) {
                if ("More details".equals(button.path("label").asString(""))) action = button.path("custom_id").asString("");
            }
        }
        assertThat(visited).isLessThan(15);
        assertThat(text).contains("END-DEFINITION", "END-ETYMOLOGY", "Example with word.", "French: mot");
        var sourceMessage = bot.reply(json.valueToTree(Map.of("type", 3, "user", Map.of("id", user),
                "data", Map.of("custom_id", "sources:" + id + ":0"))));
        assertThat(sourceMessage.content().length()).isLessThanOrEqualTo(2000);
        assertThat(sourceMessage.content()).contains(first, second);
        assertThat(sourceMessage.content()).contains("<" + second + ">");
    }
}
