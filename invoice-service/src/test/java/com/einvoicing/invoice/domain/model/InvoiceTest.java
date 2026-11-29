package com.einvoicing.invoice.domain.model;

import com.einvoicing.invoice.domain.exception.InvalidInvoiceStateException;
import com.einvoicing.invoice.domain.model.aggregate.Invoice;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.Money;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class InvoiceTest {

    @Test
    void create_shouldCalculateTotal_andSetStatusReceived() {
        InvoiceLine line = new InvoiceLine(
                "consulting",
                10,
                Money.eur("150.00")
        );

        Invoice invoice = Invoice.create(
                "INV-2026-001",
                "BE0123456789",
                "BE9876543210",
                List.of(line)
        );

        assertThat(invoice.getInvoiceNumber()).isEqualTo("INV-2026-001");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.RECEIVED);
        assertThat(invoice.getTotalAmount().amount()).isEqualByComparingTo("1500.00");
        assertThat(invoice.getTotalAmount().currency()).isEqualTo("EUR");
        assertThat(invoice.getLines()).hasSize(1);
        assertThat(invoice.getId()).isNotNull();
    }

    @Test
    void create_shouldReject_whenNoLines() {
        assertThatThrownBy(() -> Invoice.create("INV-1", "BE01", "BE02", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invoice must have at least one line");
    }

    @Test
    void markAsValidated_shouldWork_fromReceived() {
        Invoice invoice = sampleInvoice();

        invoice.markAsValidated();

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.VALIDATED);
    }

    @Test
    void markAsValidated_shouldBeIdempotent_andIgnoreProgressedStates() {
        Invoice invoice = sampleInvoice();

        invoice.markAsValidated();
        invoice.markAsValidated(); // Duplicate event
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.VALIDATED);

        invoice.markAsApproved();
        invoice.markAsValidated(); // Out-of-order late event
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);
    }

    @Test
    void markAsApproved_shouldWork_fromWaitingApproval_andDirectlyFromValidated() {
        Invoice manualApprovalInvoice = sampleInvoice();
        manualApprovalInvoice.markAsValidated();
        manualApprovalInvoice.markAsWaitingApproval();
        manualApprovalInvoice.markAsApproved();
        assertThat(manualApprovalInvoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);

        // Auto-approval flow (< 1000 EUR) slaat WAITING_APPROVAL over
        Invoice autoApprovalInvoice = sampleInvoice();
        autoApprovalInvoice.markAsValidated();
        autoApprovalInvoice.markAsApproved();
        assertThat(autoApprovalInvoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);
    }

    @Test
    void markAsApproved_shouldBeIdempotent_andRejectWhenRejected() {
        Invoice invoice = sampleInvoice();
        invoice.markAsValidated();
        invoice.markAsWaitingApproval();
        invoice.markAsApproved();

        invoice.markAsApproved(); // Duplicate event
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.APPROVED);

        Invoice rejectedInvoice = sampleInvoice();
        rejectedInvoice.markAsRejected("Invalid VAT");
        assertThatThrownBy(rejectedInvoice::markAsApproved)
                .isInstanceOf(InvalidInvoiceStateException.class);
    }

    private Invoice sampleInvoice() {
        return Invoice.create(
                "INV-1",
                "BE01",
                "BE02",
                List.of(new InvoiceLine("X", 1, Money.eur("10.00")))
        );
    }
}