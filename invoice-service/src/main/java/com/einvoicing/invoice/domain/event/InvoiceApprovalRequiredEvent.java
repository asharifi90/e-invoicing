package com.einvoicing.invoice.domain.event;

import java.util.UUID;

public class InvoiceApprovalRequiredEvent {
    private UUID invoiceId;

    public InvoiceApprovalRequiredEvent() {}

    public InvoiceApprovalRequiredEvent(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }

    public UUID getInvoiceId() {
        return invoiceId;
    }

    public void setInvoiceId(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }
}