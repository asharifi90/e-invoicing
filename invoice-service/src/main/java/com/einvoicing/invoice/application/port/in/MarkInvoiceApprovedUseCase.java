package com.einvoicing.invoice.application.port.in;

import java.util.UUID;

public interface MarkInvoiceApprovedUseCase {
    void markApproved(UUID invoiceId);
}