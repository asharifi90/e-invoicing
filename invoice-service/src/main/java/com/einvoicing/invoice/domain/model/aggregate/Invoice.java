package com.einvoicing.invoice.domain.model.aggregate;

import com.einvoicing.invoice.domain.exception.InvalidInvoiceStateException;
import com.einvoicing.invoice.domain.model.valueObject.InvoiceId;
import com.einvoicing.invoice.domain.model.InvoiceLine;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.Money;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class Invoice {

    private final InvoiceId id;
    private final String invoiceNumber;
    private final String sellerVatNumber;
    private final String buyerVatNumber;
    private final List<InvoiceLine> lines;
    private final Money totalAmount;
    private InvoiceStatus status;
    private final Instant receivedAt;
    private String rejectionReason;

    public Invoice(InvoiceId id,
                   String invoiceNumber,
                   String sellerVatNumber,
                   String buyerVatNumber,
                   List<InvoiceLine> lines,
                   Money totalAmount,
                   InvoiceStatus status,
                   Instant receivedAt,
                   String rejectionReason) {
        this.id = Objects.requireNonNull(id);
        this.invoiceNumber = Objects.requireNonNull(invoiceNumber);
        this.sellerVatNumber = Objects.requireNonNull(sellerVatNumber);
        this.buyerVatNumber = Objects.requireNonNull(buyerVatNumber);
        this.lines = List.copyOf(lines);
        this.totalAmount = Objects.requireNonNull(totalAmount);
        this.status = Objects.requireNonNull(status);
        this.receivedAt = Objects.requireNonNull(receivedAt);
        this.rejectionReason = rejectionReason;
    }

    public static Invoice create(String invoiceNumber,
                                 String sellerVatNumber,
                                 String buyerVatNumber,
                                 List<InvoiceLine> lines){
        if (invoiceNumber == null || invoiceNumber.isBlank()){
            throw new IllegalArgumentException("invoice number is required");
        }
        if (lines == null || lines.isEmpty()){
            throw new IllegalArgumentException("invoice must have at least one line");
        }

        Money total = lines.stream()
                .map(InvoiceLine::getLineTotal)
                .reduce(Money::add)
                .orElseThrow();

        return  new Invoice(
                InvoiceId.generate(),
                invoiceNumber,
                sellerVatNumber,
                buyerVatNumber,
                lines,
                total,
                InvoiceStatus.RECEIVED,
                Instant.now(),
                null
        );
    }

    public static Invoice reconstitute(InvoiceId id,
                                       String invoiceNumber,
                                       String sellerVatNumber,
                                       String buyerVatNumber,
                                       List<InvoiceLine> lines,
                                       Money totalAmount,
                                       InvoiceStatus status,
                                       Instant receivedAt,
                                       String rejectionReason){
        return new Invoice(
                id,
                invoiceNumber,
                sellerVatNumber,
                buyerVatNumber,
                lines,
                totalAmount,
                status,
                receivedAt,
                rejectionReason
        );
    }

    public void markAsRejected(String reason) {
        if (this.status == InvoiceStatus.REJECTED) {
            return; // Idempotent
        }
        if (this.status == InvoiceStatus.PAID || this.status == InvoiceStatus.PAYMENT_FAILED) {
            throw new InvalidInvoiceStateException("Cannot mark REJECTED when status is " + this.status);
        }
        this.status = InvoiceStatus.REJECTED;
        this.rejectionReason = reason;
    }

    public void markPaymentFailed(String reason) {
        if (this.status == InvoiceStatus.PAID || this.status == InvoiceStatus.PAYMENT_FAILED) {
            return; // Idempotent
        }
        if (this.status == InvoiceStatus.REJECTED) {
            throw new InvalidInvoiceStateException("Cannot mark PAYMENT_FAILED for a REJECTED invoice");
        }
        this.status = InvoiceStatus.PAYMENT_FAILED;
        this.rejectionReason = reason;
    }

    public void markPaid(String providerReference) {
        if (this.status == InvoiceStatus.PAID) {
            return; // Idempotent
        }
        if (this.status == InvoiceStatus.REJECTED) {
            throw new InvalidInvoiceStateException("Cannot mark PAID for a REJECTED invoice");
        }
        if (this.status == InvoiceStatus.RECEIVED) {
            throw new InvalidInvoiceStateException("Cannot mark PAID for a RECEIVED invoice");
        }

        this.status = InvoiceStatus.PAID;
        this.rejectionReason = null;
    }

    public void markAsValidated() {
        if (this.status != InvoiceStatus.RECEIVED) {
            return;
        }
        this.status = InvoiceStatus.VALIDATED;
    }

    public void markAsWaitingApproval() {
        if (this.status == InvoiceStatus.RECEIVED || this.status == InvoiceStatus.VALIDATED) {
            this.status = InvoiceStatus.WAITING_APPROVAL;
        }
    }

    public void markAsApproved() {
        if (this.status == InvoiceStatus.REJECTED) {
            throw new InvalidInvoiceStateException("Cannot mark APPROVED for a REJECTED invoice");
        }
        if (this.status == InvoiceStatus.RECEIVED
                || this.status == InvoiceStatus.VALIDATED
                || this.status == InvoiceStatus.WAITING_APPROVAL) {
            this.status = InvoiceStatus.APPROVED;
        }
    }

    public InvoiceId getId() {
        return id;
    }

    public String getInvoiceNumber() {
        return invoiceNumber;
    }

    public String getSellerVatNumber() {
        return sellerVatNumber;
    }

    public String getBuyerVatNumber() {
        return buyerVatNumber;
    }

    public List<InvoiceLine> getLines() {
        return Collections.unmodifiableList(lines);
    }

    public Money getTotalAmount() {
        return totalAmount;
    }

    public InvoiceStatus getStatus() {
        return status;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }
}
