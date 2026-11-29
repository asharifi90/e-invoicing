package com.einvoicing.invoice.application.service;

import com.einvoicing.invoice.application.port.in.ReceiveInvoiceUseCase;
import com.einvoicing.invoice.application.port.out.IdempotencyStore;
import com.einvoicing.invoice.application.port.out.InvoiceRepository;
import com.einvoicing.invoice.application.port.out.OutboxWriter;
import com.einvoicing.invoice.config.TracingKafkaSupport;
import com.einvoicing.invoice.domain.event.InvoiceReceivedEvent;
import com.einvoicing.invoice.domain.exception.IdempotencyKeyConflictException;
import com.einvoicing.invoice.domain.model.InvoiceLine;
import com.einvoicing.invoice.domain.model.aggregate.Invoice;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.InvoiceId;
import com.einvoicing.invoice.domain.model.valueObject.Money;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReceiveInvoiceServiceTest {

    private static final String TRACE_PARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Mock
    private InvoiceRepository invoiceRepository;

    @Mock
    private OutboxWriter outboxWriter;

    @Mock
    private IdempotencyStore idempotencyStore;

    @Mock
    private Tracer tracer;

    @Mock
    private TracingKafkaSupport tracingKafkaSupport;

    private final TransactionTemplate transactionTemplate = new TransactionTemplate() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(null);
        }
    };

    private ReceiveInvoiceService service;

    @BeforeEach
    void setUp() {
        service = new ReceiveInvoiceService(
                invoiceRepository,
                outboxWriter,
                idempotencyStore,
                tracer,
                tracingKafkaSupport,
                transactionTemplate
        );
    }

    @Test
    void receive_shouldSaveInvoiceEnqueueOutboxAndStoreIdempotencyKey() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-1", "150.00");
        String expectedHash = ReceiveInvoiceService.requestHash(command);

        when(idempotencyStore.findByKey("idem-123")).thenReturn(Optional.empty());
        when(invoiceRepository.findByInvoiceNumber("INV-1")).thenReturn(Optional.empty());
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tracingKafkaSupport.currentTraceParent()).thenReturn(TRACE_PARENT);

        ReceiveInvoiceUseCase.ReceiveResult result = service.receive(command, "idem-123");

        assertThat(result.created()).isTrue();
        assertThat(result.invoice().getInvoiceNumber()).isEqualTo("INV-1");
        assertThat(result.invoice().getTotalAmount().amount()).isEqualByComparingTo("1500.00");

        ArgumentCaptor<InvoiceReceivedEvent> eventCaptor = ArgumentCaptor.forClass(InvoiceReceivedEvent.class);
        verify(outboxWriter).enqueue(
                eq("Invoice"),
                eq(result.invoice().getId().value().toString()),
                eq("InvoiceReceived"),
                eventCaptor.capture(),
                eq(TRACE_PARENT)
        );
        assertThat(eventCaptor.getValue().getInvoiceNumber()).isEqualTo("INV-1");
        assertThat(eventCaptor.getValue().getTotalAmount()).isEqualByComparingTo("1500.00");

        verify(idempotencyStore).save("idem-123", expectedHash, result.invoice().getId());
    }

    @Test
    void receive_withoutIdempotencyKey_shouldSaveAndEnqueueWithoutStoringKey() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-2", "100.00");

        when(invoiceRepository.findByInvoiceNumber("INV-2")).thenReturn(Optional.empty());
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tracingKafkaSupport.currentTraceParent()).thenReturn(TRACE_PARENT);

        Invoice saved = service.receive(command);

        assertThat(saved.getInvoiceNumber()).isEqualTo("INV-2");
        verify(outboxWriter).enqueue(eq("Invoice"), anyString(), eq("InvoiceReceived"), any(), eq(TRACE_PARENT));
        verifyNoInteractions(idempotencyStore);
    }

    @Test
    void receive_whenIdempotencyKeyExistsWithSamePayload_shouldReplayExistingInvoice() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-1", "150.00");
        String matchingHash = ReceiveInvoiceService.requestHash(command);
        InvoiceId existingId = new InvoiceId(UUID.randomUUID());
        Invoice existingInvoice = existingInvoice(existingId, "INV-1");

        IdempotencyStore.IdempotencyRequest storedRequest = mock(IdempotencyStore.IdempotencyRequest.class);
        when(storedRequest.requestHash()).thenReturn(matchingHash);
        when(storedRequest.invoiceId()).thenReturn(existingId);

        when(idempotencyStore.findByKey("idem-123")).thenReturn(Optional.of(storedRequest));
        when(invoiceRepository.findById(existingId)).thenReturn(Optional.of(existingInvoice));

        ReceiveInvoiceUseCase.ReceiveResult result = service.receive(command, "idem-123");

        assertThat(result.created()).isFalse();
        assertThat(result.invoice()).isSameAs(existingInvoice);
        verify(invoiceRepository, never()).save(any());
        verifyNoInteractions(outboxWriter);
    }

    @Test
    void receive_whenIdempotencyKeyExistsWithDifferentPayload_shouldThrowConflict() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-1", "250.00");

        IdempotencyStore.IdempotencyRequest storedRequest = mock(IdempotencyStore.IdempotencyRequest.class);
        when(storedRequest.requestHash()).thenReturn("different-sha256-hash");

        when(idempotencyStore.findByKey("idem-123")).thenReturn(Optional.of(storedRequest));

        assertThatThrownBy(() -> service.receive(command, "idem-123"))
                .isInstanceOf(IdempotencyKeyConflictException.class);

        verify(invoiceRepository, never()).save(any());
        verifyNoInteractions(outboxWriter);
    }

    @Test
    void receive_whenDuplicateInvoiceNumber_shouldReturnExistingInvoiceAndBindIdempotencyKey() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-1", "150.00");
        String expectedHash = ReceiveInvoiceService.requestHash(command);
        InvoiceId existingId = new InvoiceId(UUID.randomUUID());
        Invoice existingInvoice = existingInvoice(existingId, "INV-1");

        when(idempotencyStore.findByKey("idem-new")).thenReturn(Optional.empty());
        when(invoiceRepository.findByInvoiceNumber("INV-1")).thenReturn(Optional.of(existingInvoice));

        ReceiveInvoiceUseCase.ReceiveResult result = service.receive(command, "idem-new");

        assertThat(result.created()).isFalse();
        assertThat(result.invoice()).isSameAs(existingInvoice);
        verify(idempotencyStore).save("idem-new", expectedHash, existingId);
        verify(invoiceRepository, never()).save(any());
        verifyNoInteractions(outboxWriter);
    }

    @Test
    void receive_whenConcurrentDataIntegrityViolationOccurs_shouldRetryAndReplayWinner() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand command = sampleCommand("INV-RACE", "150.00");
        String matchingHash = ReceiveInvoiceService.requestHash(command);
        InvoiceId winnerId = new InvoiceId(UUID.randomUUID());
        Invoice winnerInvoice = existingInvoice(winnerId, "INV-RACE");

        IdempotencyStore.IdempotencyRequest storedRequest = mock(IdempotencyStore.IdempotencyRequest.class);
        when(storedRequest.requestHash()).thenReturn(matchingHash);
        when(storedRequest.invoiceId()).thenReturn(winnerId);

        when(idempotencyStore.findByKey("idem-race")).thenReturn(Optional.of(storedRequest));
        when(invoiceRepository.findById(winnerId)).thenReturn(Optional.of(winnerInvoice));

        AtomicInteger attempts = new AtomicInteger(0);
        TransactionTemplate flakyCommitTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                if (attempts.getAndIncrement() == 0) {
                    throw new DataIntegrityViolationException("duplicate key value violates unique constraint");
                }
                return action.doInTransaction(null);
            }
        };

        ReceiveInvoiceService concurrentService = new ReceiveInvoiceService(
                invoiceRepository,
                outboxWriter,
                idempotencyStore,
                tracer,
                tracingKafkaSupport,
                flakyCommitTemplate
        );

        ReceiveInvoiceUseCase.ReceiveResult result = concurrentService.receive(command, "idem-race");

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(result.created()).isFalse();
        assertThat(result.invoice()).isSameAs(winnerInvoice);
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void requestHash_shouldNormalizeTrailingZerosInAmount() {
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand cmdWithDecimals = sampleCommand("INV-1", "150.00");
        ReceiveInvoiceUseCase.ReceiveInvoiceCommand cmdWithoutDecimals = sampleCommand("INV-1", "150");

        assertThat(ReceiveInvoiceService.requestHash(cmdWithDecimals))
                .isEqualTo(ReceiveInvoiceService.requestHash(cmdWithoutDecimals));
    }

    private ReceiveInvoiceUseCase.ReceiveInvoiceCommand sampleCommand(String invoiceNumber, String unitPrice) {
        return new ReceiveInvoiceUseCase.ReceiveInvoiceCommand(
                invoiceNumber,
                "BE0123456789",
                "BE9876543210",
                List.of(new InvoiceLine("Consulting", 10, Money.eur(unitPrice)))
        );
    }

    private Invoice existingInvoice(InvoiceId id, String invoiceNumber) {
        return Invoice.reconstitute(
                id,
                invoiceNumber,
                "BE0123456789",
                "BE9876543210",
                List.of(),
                Money.eur("1500.00"),
                InvoiceStatus.RECEIVED,
                Instant.now(),
                null
        );
    }
}