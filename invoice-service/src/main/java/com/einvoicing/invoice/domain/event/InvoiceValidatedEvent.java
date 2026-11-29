package com.einvoicing.invoice.domain.event;

import java.util.UUID;

public class InvoiceValidatedEvent {
    private UUID invoiceId;

    public InvoiceValidatedEvent() {}

    public InvoiceValidatedEvent(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }

    public UUID getInvoiceId() {
        return invoiceId;
    }

    public void setInvoiceId(UUID invoiceId) {
        this.invoiceId = invoiceId;
    }
}