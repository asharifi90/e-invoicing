package com.einvoicing.payment.application.service;

import com.einvoicing.payment.application.port.out.OutboxWriter;
import com.einvoicing.payment.application.port.out.PaymentIdempotencyStore;
import com.einvoicing.payment.application.port.out.dto.PaymentAttemptStatus;
import com.einvoicing.payment.application.port.out.dto.PaymentProviderResult;
import com.einvoicing.payment.domain.event.InvoiceApprovedEvent;
import com.einvoicing.payment.domain.event.PaymentFailedEvent;
import com.einvoicing.payment.domain.event.PaymentSucceededEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProcessApprovedInvoiceServiceTest {

    @Mock
    private PaymentIdempotencyStore idempotencyStore;

    @Mock
    private ResilientPaymentGateway resilientPaymentGateway;

    @Mock
    private OutboxWriter outboxWriter;

    @Mock
    private PaymentMetrics paymentMetrics;

    @Mock
    private TransactionTemplate transactionTemplate;

    private ProcessApprovedInvoiceService service;

    @BeforeEach
    void setUp() {
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });

        lenient().doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());

        service = new ProcessApprovedInvoiceService(
                outboxWriter,
                resilientPaymentGateway,
                idempotencyStore,
                paymentMetrics,
                transactionTemplate
        );
    }

    private InvoiceApprovedEvent approvedEvent(UUID invoiceId) {
        InvoiceApprovedEvent event = new InvoiceApprovedEvent();
        event.setInvoiceId(invoiceId);
        event.setInvoiceNumber("INV-1");
        event.setTotalAmount(new BigDecimal("30.00"));
        event.setCurrency("EUR");
        event.setMode("AUTO");
        return event;
    }

    @Test
    void handle_firstAttempt_success_chargesAndPublishesSucceeded() {
        UUID invoiceId = UUID.randomUUID();
        InvoiceApprovedEvent event = approvedEvent(invoiceId);

        when(idempotencyStore.tryBegin(invoiceId, event.getInvoiceNumber())).thenReturn(true);
        when(resilientPaymentGateway.charge(
                eq(invoiceId),
                eq("INV-1"),
                eq(new BigDecimal("30.00")),
                eq("EUR")
        )).thenReturn(CompletableFuture.completedFuture(PaymentProviderResult.success("SIM-123")));

        service.handle(event);

        verify(resilientPaymentGateway).charge(invoiceId, "INV-1", new BigDecimal("30.00"), "EUR");
        InOrder order = inOrder(idempotencyStore, outboxWriter);
        order.verify(idempotencyStore).markSucceeded(invoiceId, "SIM-123");
        order.verify(outboxWriter).enqueue(eq("payment.succeeded"), any(PaymentSucceededEvent.class));
        verify(paymentMetrics).success();
        verify(outboxWriter, never()).enqueue(eq("payment.failed"), any());
    }

    @Test
    void handle_firstAttempt_providerFailure_publishesFailed() {
        UUID invoiceId = UUID.randomUUID();
        InvoiceApprovedEvent event = approvedEvent(invoiceId);

        when(idempotencyStore.tryBegin(invoiceId, event.getInvoiceNumber())).thenReturn(true);
        when(resilientPaymentGateway.charge(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(PaymentProviderResult.failure("provider down")));

        service.handle(event);

        InOrder order = inOrder(idempotencyStore, outboxWriter);
        order.verify(idempotencyStore).markFailed(invoiceId, "provider down");
        order.verify(outboxWriter).enqueue(eq("payment.failed"), any(PaymentFailedEvent.class));
        verify(paymentMetrics).failed();
        verify(outboxWriter, never()).enqueue(eq("payment.succeeded"), any());
    }

    @Test
    void handle_duplicateWhenSucceeded_skipsCharge() {
        UUID invoiceId = UUID.randomUUID();
        InvoiceApprovedEvent event = approvedEvent(invoiceId);

        when(idempotencyStore.tryBegin(invoiceId, event.getInvoiceNumber())).thenReturn(false);
        when(idempotencyStore.findStatus(invoiceId))
                .thenReturn(Optional.of(PaymentAttemptStatus.SUCCEEDED));

        service.handle(event);

        verify(resilientPaymentGateway, never()).charge(any(), any(), any(), any());
        verify(idempotencyStore, never()).markSucceeded(any(), any());
        verify(idempotencyStore, never()).markFailed(any(), any());
        verify(paymentMetrics).duplicateSkipped();
        verifyNoInteractions(outboxWriter);
    }

    @Test
    void handle_tryBeginFalse_whenStatusFailed_skipsCharge() {
        UUID invoiceId = UUID.randomUUID();
        InvoiceApprovedEvent event = approvedEvent(invoiceId);

        when(idempotencyStore.tryBegin(invoiceId, event.getInvoiceNumber())).thenReturn(false);
        when(idempotencyStore.findStatus(invoiceId))
                .thenReturn(Optional.of(PaymentAttemptStatus.FAILED));

        service.handle(event);

        verify(resilientPaymentGateway, never()).charge(any(), any(), any(), any());
        verify(paymentMetrics).duplicateSkipped();
        verifyNoInteractions(outboxWriter);
    }

    @Test
    void handle_afterFailed_tryBeginTrue_chargesAgain() {
        UUID invoiceId = UUID.randomUUID();
        InvoiceApprovedEvent event = approvedEvent(invoiceId);

        when(idempotencyStore.tryBegin(invoiceId, event.getInvoiceNumber())).thenReturn(true);
        when(resilientPaymentGateway.charge(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(PaymentProviderResult.success("SIM-RETRY")));

        service.handle(event);

        verify(resilientPaymentGateway).charge(invoiceId, "INV-1", new BigDecimal("30.00"), "EUR");
        verify(idempotencyStore).markSucceeded(invoiceId, "SIM-RETRY");
        verify(outboxWriter).enqueue(eq("payment.succeeded"), any(PaymentSucceededEvent.class));
    }
}