package com.example.notification.messaging;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class TransferCompletedListenerTest {

    @Mock
    private NotificationService notificationService;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private TransferCompletedListener listener;

    @BeforeEach
    void setUp() {
        listener = new TransferCompletedListener(jsonMapper, notificationService);
    }

    @Test
    @DisplayName("A valid JSON message is converted to an event and processed")
    void validMessageIsProcessed() {
        TransferCompletedEvent sent = new TransferCompletedEvent(
                "evt-1", 1, Instant.parse("2026-12-10T07:15:30Z"),
                1L, 2L, new BigDecimal("500.00"), "REF-103", "Rent");
        String json = jsonMapper.writeValueAsString(sent);

        listener.onMessage(json);

        ArgumentCaptor<TransferCompletedEvent> captor = ArgumentCaptor.forClass(TransferCompletedEvent.class);
        verify(notificationService).process(captor.capture());
        assertThat(captor.getValue().eventId()).isEqualTo("evt-1");
        assertThat(captor.getValue().fromAccountId()).isEqualTo(1L);
        assertThat(captor.getValue().toAccountId()).isEqualTo(2L);
        assertThat(captor.getValue().referenceId()).isEqualTo("REF-103");
    }

    @Test
    @DisplayName("Text that is not JSON is rejected as a poison message")
    void invalidJsonIsPoison() {
        assertThatThrownBy(() -> listener.onMessage("this is not json"))
                .isInstanceOf(PoisonMessageException.class);

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("JSON that breaks the event's own rules (amount 0) is rejected as a poison message")
    void invalidEventIsPoison() {
        String json = """
                {"eventId":"evt-1","schemaVersion":1,"occurredAt":"2026-12-10T07:15:30Z",
                 "fromAccountId":1,"toAccountId":2,"amount":0,"referenceId":"REF-103","description":null}
                """;

        assertThatThrownBy(() -> listener.onMessage(json))
                .isInstanceOf(PoisonMessageException.class);

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("A processing failure is not hidden, so Kafka's retry handling can act on it")
    void processingFailurePropagates() {
        String json = jsonMapper.writeValueAsString(new TransferCompletedEvent(
                "evt-1", 1, Instant.parse("2026-12-10T07:15:30Z"),
                1L, 2L, new BigDecimal("500.00"), "REF-103", null));
        doThrow(new IllegalStateException("database down")).when(notificationService).process(any());

        assertThatThrownBy(() -> listener.onMessage(json))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database down");
    }
}
