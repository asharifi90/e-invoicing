package com.einvoicing.invoice.domain.event;

import java.util.UUID;

public class InvoiceApprovedEvent {
    private UUID invoiceId;

    public InvoiceApprovedEvent() {}

    public InvoiceApprovedEvent(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }

    public UUID getInvoiceId() {
        return invoiceId;
    }

    public void setInvoiceId(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }
}