package com.einvoicing.invoice.application.port.in;

import java.util.UUID;

public interface MarkInvoiceWaitingApprovalUseCase {
    void markWaitingApproval(UUID invoiceId);
}