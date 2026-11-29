package com.einvoicing.invoice.application.port.in;

import java.util.UUID;

public interface MarkInvoiceValidatedUseCase {
    void markValidated(UUID invoiceId);
}