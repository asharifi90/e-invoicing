package com.einvoicing.payment.adapter.out.persistence;

import com.einvoicing.payment.adapter.out.persistence.entity.OutboxEventEntity;
import com.einvoicing.payment.adapter.out.persistence.repository.OutboxEventJpaRepository;
import com.einvoicing.payment.domain.event.PaymentFailedEvent;
import com.einvoicing.payment.domain.event.PaymentSucceededEvent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JpaOutboxWriterTest {

    @Mock
    private OutboxEventJpaRepository repository;

    @Mock
    private Tracer tracer;

    @Mock
    private Propagator propagator;

    private ObjectMapper objectMapper;
    private JpaOutboxWriter writer;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        writer = new JpaOutboxWriter(repository, objectMapper, tracer, propagator);
    }

    @Test
    void enqueue_serializesSucceededEventWithInvoiceListenerFields() throws Exception {
        UUID invoiceId = UUID.randomUUID();
        PaymentSucceededEvent event = PaymentSucceededEvent.of(
                invoiceId, "INV-1", new BigDecimal("12.50"), "EUR", "provider-123");

        writer.enqueue("payment.succeeded", event);

        OutboxEventEntity saved = savedOutboxEvent();
        var payload = objectMapper.readTree(saved.getPayload());
        assertThat(saved.getTopic()).isEqualTo("payment.succeeded");
        assertThat(payload.get("invoiceId").asString()).isEqualTo(invoiceId.toString());
        assertThat(payload.get("invoiceNumber").asString()).isEqualTo("INV-1");
        assertThat(payload.get("amount").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(payload.get("currency").asString()).isEqualTo("EUR");
        assertThat(payload.get("providerReference").asString()).isEqualTo("provider-123");
        assertThat(payload.get("eventId")).isNotNull();
        assertThat(payload.get("paidAt")).isNotNull();
        verifyNoInteractions(propagator);
    }

    @Test
    void enqueue_serializesFailedEventWithInvoiceListenerFields() throws Exception {
        UUID invoiceId = UUID.randomUUID();
        PaymentFailedEvent event = PaymentFailedEvent.of(
                invoiceId, "INV-1", "provider down", new BigDecimal("12.50"), "EUR");

        writer.enqueue("payment.failed", event);

        OutboxEventEntity saved = savedOutboxEvent();
        var payload = objectMapper.readTree(saved.getPayload());
        assertThat(saved.getTopic()).isEqualTo("payment.failed");
        assertThat(payload.get("invoiceId").asString()).isEqualTo(invoiceId.toString());
        assertThat(payload.get("invoiceNumber").asString()).isEqualTo("INV-1");
        assertThat(payload.get("amount").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(payload.get("currency").asString()).isEqualTo("EUR");
        assertThat(payload.get("reason").asString()).isEqualTo("provider down");
        assertThat(payload.get("eventId")).isNotNull();
        assertThat(payload.get("failedAt")).isNotNull();
    }

    @Test
    void enqueue_whenActiveSpanExists_injectsTraceContext() {
        Span span = mock(Span.class);
        TraceContext traceContext = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(traceContext);

        PaymentSucceededEvent event = PaymentSucceededEvent.of(
                UUID.randomUUID(), "INV-2", new BigDecimal("50.00"), "EUR", "provider-456");

        writer.enqueue("payment.succeeded", event);

        verify(propagator).inject(eq(traceContext), anyMap(), any());
        verify(repository).save(any(OutboxEventEntity.class));
    }

    @Test
    void enqueue_whenSerializationFails_throwsIllegalArgumentException() {
        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any())).thenThrow(mock(JacksonException.class));
        JpaOutboxWriter failingWriter = new JpaOutboxWriter(repository, failingMapper, tracer, propagator);

        assertThatThrownBy(() -> failingWriter.enqueue("payment.succeeded", new Object()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Cannot serialize payment event for outbox");

        verifyNoInteractions(repository);
    }

    private OutboxEventEntity savedOutboxEvent() {
        ArgumentCaptor<OutboxEventEntity> captor = ArgumentCaptor.forClass(OutboxEventEntity.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }
}