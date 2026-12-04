package net.inpercima.mittagstisch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

class AiServiceTest {

    @Test
    void weeklyImagePromptIncludesAllDishesAndIndependentDateStatuses() {
        ChatClient client = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        when(client.prompt(any(Prompt.class)).call().content()).thenReturn("{}");
        clearInvocations(client);
        AiService service = new AiService(client);
        String image = "data:image/png;base64,YQ==";

        service.extractWeeklyDishesFromImage(image, LocalDate.of(2026, 3, 23), LocalDate.of(2026, 3, 27),
                LocalDate.of(2026, 3, 27), LocalDate.of(2026, 3, 28));

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(client).prompt(prompt.capture());
        UserMessage message = (UserMessage) prompt.getValue().getInstructions().getFirst();
        assertThat(message.getText()).contains("alle Hauptgerichte", "nicht nur den ersten Eintrag",
                "beide dieselben vollständigen Gerichte", "2026-03-27", "2026-03-28",
                "NEXT_WEEK", "OUTDATED", "NO_DATA");
        assertThat(message.getText()).doesNotContain("niemals mehreren Tagen", "genau einem Wochentag");
        assertThat(message.getMedia()).hasSize(1);
        assertThat(message.getMedia().getFirst().getData().toString()).isEqualTo(image);
    }
}
