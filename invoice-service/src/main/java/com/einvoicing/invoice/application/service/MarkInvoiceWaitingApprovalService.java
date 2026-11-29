package com.einvoicing.invoice.application.service;

import com.einvoicing.invoice.application.port.in.MarkInvoiceWaitingApprovalUseCase;
import com.einvoicing.invoice.application.port.out.InvoiceRepository;
import com.einvoicing.invoice.domain.model.aggregate.Invoice;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.InvoiceId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class MarkInvoiceWaitingApprovalService implements MarkInvoiceWaitingApprovalUseCase {

    private final InvoiceRepository invoiceRepository;
    private final TransactionTemplate transactionTemplate;

    public MarkInvoiceWaitingApprovalService(InvoiceRepository invoiceRepository,
                                             TransactionTemplate transactionTemplate) {
        this.invoiceRepository = invoiceRepository;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void markWaitingApproval(UUID invoiceId) {
        transactionTemplate.executeWithoutResult(status -> {
            Invoice invoice = invoiceRepository.findById(new InvoiceId(invoiceId))
                    .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

            InvoiceStatus previousStatus = invoice.getStatus();
            invoice.markAsWaitingApproval();

            if (previousStatus != invoice.getStatus()) {
                invoiceRepository.save(invoice);
            }
        });
    }
}