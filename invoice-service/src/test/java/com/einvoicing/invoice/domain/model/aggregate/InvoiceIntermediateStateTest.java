package com.einvoicing.invoice.domain.model.aggregate;

import com.einvoicing.invoice.domain.exception.InvalidInvoiceStateException;
import com.einvoicing.invoice.domain.model.InvoiceLine;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.Money;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvoiceIntermediateStateTest {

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

        // Vertraagde events van eerdere topics mogen status PAID niet overschrijven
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

    private Invoice newInvoice() {
        return Invoice.create(
                "INV-100",
                "BE0123456789",
                "BE9876543210",
                List.of(new InvoiceLine("Development", 1, Money.eur("500.00")))
        );
    }
}