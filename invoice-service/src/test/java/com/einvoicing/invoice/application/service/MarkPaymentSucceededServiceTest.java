package com.einvoicing.invoice.application.service;

import com.einvoicing.invoice.application.port.out.InvoiceRepository;
import com.einvoicing.invoice.domain.model.aggregate.Invoice;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.InvoiceId;
import com.einvoicing.invoice.domain.model.valueObject.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MarkPaymentSucceededServiceTest {

    @Mock
    private InvoiceRepository invoiceRepository;

    @Mock
    private InvoiceMetricsRecorder metricsRecorder;

    private final TransactionTemplate transactionTemplate = new TransactionTemplate() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(null);
        }
    };

    private MarkPaymentSucceededService service;

    @BeforeEach
    void setUp() {
        service = new MarkPaymentSucceededService(invoiceRepository, transactionTemplate, metricsRecorder);
    }

    @Test
    void markPaid_shouldMarkInvoicePaidAndSaveIt() {
        UUID invoiceUuid = UUID.randomUUID();
        InvoiceId invoiceId = new InvoiceId(invoiceUuid);
        Invoice invoice = invoice(invoiceId, InvoiceStatus.APPROVED);
        when(invoiceRepository.findById(invoiceId)).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(invoice)).thenReturn(invoice);

        service.markPaid(invoiceUuid, "payment-123");

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
        verify(invoiceRepository).findById(invoiceId);
        verify(invoiceRepository).save(invoice);
        verify(metricsRecorder).recordE2eDuration(eq(invoice), any(Instant.class), eq("PAID"));
    }

    @Test
    void markPaid_shouldThrowAndNotSaveWhenInvoiceDoesNotExist() {
        UUID invoiceUuid = UUID.randomUUID();
        InvoiceId invoiceId = new InvoiceId(invoiceUuid);
        when(invoiceRepository.findById(invoiceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markPaid(invoiceUuid, "payment-123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invoice not found: " + invoiceUuid);

        verify(invoiceRepository).findById(invoiceId);
        verifyNoMoreInteractions(invoiceRepository);
        verifyNoInteractions(metricsRecorder);
    }

    private Invoice invoice(InvoiceId id, InvoiceStatus status) {
        return Invoice.reconstitute(
                id,
                "INV-1",
                "BE0123456789",
                "BE9876543210",
                List.of(),
                Money.eur("10.00"),
                status,
                Instant.now(),
                null
        );
    }
}