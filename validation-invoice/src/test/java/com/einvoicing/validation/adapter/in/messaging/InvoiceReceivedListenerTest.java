package com.einvoicing.validation.adapter.in.messaging;

import com.einvoicing.validation.adapter.out.memory.InMemoryProcessedEventStore;
import com.einvoicing.validation.application.port.in.ValidateInvoiceUseCase;
import com.einvoicing.validation.domain.event.InvoiceReceivedEvent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InvoiceReceivedListenerTest {

    private static final String VALID_PAYLOAD = """
            {
              "invoiceId":"87a857ee-4182-4cd1-92a5-6cf43320b559",
              "invoiceNumber":"INV-2026-001",
              "totalAmount":1500.00,
              "currency":"EUR",
              "createdAt":"2026-08-29T15:59:43.418038Z",
              "eventId":"f960d20d-34b7-42bf-b836-9a8fb66f2079"
            }
            """;

    @Mock
    private ValidateInvoiceUseCase validateInvoiceUseCase;

    @Mock
    private Tracer tracer;

    @Mock
    private Span span;

    private InvoiceReceivedListener listener;

    @BeforeEach
    void setUp() {
        listener = new InvoiceReceivedListener(
                validateInvoiceUseCase,
                new ObjectMapper(),
                new InMemoryProcessedEventStore(),
                tracer
        );
    }

    @Test
    void onMessage_parsesJson_tagsSpan_andCallsUseCase() {
        when(tracer.currentSpan()).thenReturn(span);

        listener.onMessage(record(VALID_PAYLOAD));

        verify(span).tag("invoiceId", "87a857ee-4182-4cd1-92a5-6cf43320b559");

        ArgumentCaptor<InvoiceReceivedEvent> captor = ArgumentCaptor.forClass(InvoiceReceivedEvent.class);
        verify(validateInvoiceUseCase).validateReceivedEvent(captor.capture());

        InvoiceReceivedEvent event = captor.getValue();
        assertThat(event.getInvoiceNumber()).isEqualTo("INV-2026-001");
        assertThat(event.getCurrency()).isEqualTo("EUR");
        assertThat(event.getTotalAmount()).isEqualByComparingTo("1500.00");
    }

    @Test
    void onMessage_invalidJson_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> listener.onMessage(record("not-json")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid message received")
                .hasCauseInstanceOf(JacksonException.class);

        verifyNoInteractions(validateInvoiceUseCase);
    }

    @Test
    void onMessage_processingFailure_releasesClaimAndRethrows() {
        RuntimeException failure = new RuntimeException("validation failed");
        doThrow(failure)
                .doNothing()
                .when(validateInvoiceUseCase).validateReceivedEvent(any());

        assertThatThrownBy(() -> listener.onMessage(record(VALID_PAYLOAD)))
                .isSameAs(failure);

        // Omdat de claim bij een fout wordt vrijgegeven, moet een retry wel verwerkt worden
        listener.onMessage(record(VALID_PAYLOAD));

        verify(validateInvoiceUseCase, times(2)).validateReceivedEvent(any());
    }

    @Test
    void onMessage_duplicateInvoice_skipsSecondDelivery() {
        listener.onMessage(record(VALID_PAYLOAD));
        listener.onMessage(record(VALID_PAYLOAD));

        verify(validateInvoiceUseCase, times(1)).validateReceivedEvent(any());
    }

    private ConsumerRecord<String, String> record(String payload) {
        return new ConsumerRecord<>(
                "invoice.received",
                0,
                0L,
                "87a857ee-4182-4cd1-92a5-6cf43320b559",
                payload
        );
    }
}