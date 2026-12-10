package com.einvoicing.invoice.domain.model.aggregate;

import com.einvoicing.invoice.domain.exception.InvalidInvoiceStateException;
import com.einvoicing.invoice.domain.model.InvoiceLine;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvoiceStateTransitionTest {

    private Invoice createApprovedInvoice() {
        Invoice invoice = Invoice.create("INV-123", "INV-2026-001", "INV-VAT",
                List.of(new InvoiceLine("Service", 1, Money.eur(new BigDecimal("100.00")))));
        invoice.markAsValidated();
        invoice.markAsApproved();
        return invoice;
    }

    @Test
    void manualApprovalFlow_transitionsThroughAllIntermediateStates() {
        Invoice invoice = newInvoice();
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.RECEIVED);

        invoice.markAsValidated();
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.VALIDATED);

        invoice.markAsWaitingApproval();
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.WAITING_APPROVAL);

        invoice.markAsApproved();
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);

        invoice.markPaid("prov-1");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
    }

    @Test
    void autoApprovalFlow_transitionsDirectlyFromValidatedToApproved() {
        Invoice invoice = newInvoice();
        invoice.markAsValidated();

        invoice.markAsApproved();

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);
    }

    @Test
    void outOfOrderEvents_doNotDowngradeProgressedStatus() {
        Invoice invoice = newInvoice();
        invoice.markAsValidated();
        invoice.markAsApproved();
        invoice.markPaid("prov-1");

        invoice.markAsValidated();
        invoice.markAsWaitingApproval();
        invoice.markAsApproved();

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
    }

    @Test
    void markAsApproved_whenRejected_throwsInvalidInvoiceStateException() {
        Invoice invoice = newInvoice();
        invoice.markAsRejected("Invalid VAT");

        assertThatThrownBy(invoice::markAsApproved)
                .isInstanceOf(InvalidInvoiceStateException.class);
    }

    @Test
    void markPaymentFailed_whenAlreadyPaid_shouldIgnoreAndKeepPaid() {
        Invoice invoice = createApprovedInvoice();
        invoice.markPaid("prov-1");

        invoice.markPaymentFailed("Late timeout event");

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
    }

    @Test
    void markPaid_fromReceived_shouldThrowInvalidInvoiceStateException() {
        Invoice invoice = Invoice.create("INV-123", "INV-2026-001", "INV-VAT",
                List.of(new InvoiceLine("Service", 1, Money.eur(new BigDecimal("100.00")))));

        assertThatThrownBy(() -> invoice.markPaid("prov-1"))
                .isInstanceOf(InvalidInvoiceStateException.class);
    }

    private Invoice newInvoice() {
        return Invoice.create(
                "INV-100",
                "BE0123456789",
                "BE9876543210",
                List.of(new InvoiceLine("Development", 1, Money.eur("500.00")))
        );
    }
}