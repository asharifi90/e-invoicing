// MarkInvoiceValidatedService.java
package com.einvoicing.invoice.application.service;

import com.einvoicing.invoice.application.port.in.MarkInvoiceValidatedUseCase;
import com.einvoicing.invoice.application.port.out.InvoiceRepository;
import com.einvoicing.invoice.domain.model.aggregate.Invoice;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import com.einvoicing.invoice.domain.model.valueObject.InvoiceId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class MarkInvoiceValidatedService implements MarkInvoiceValidatedUseCase {

    private final InvoiceRepository invoiceRepository;
    private final TransactionTemplate transactionTemplate;

    public MarkInvoiceValidatedService(InvoiceRepository invoiceRepository,
                                       TransactionTemplate transactionTemplate) {
        this.invoiceRepository = invoiceRepository;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void markValidated(UUID invoiceId) {
        transactionTemplate.executeWithoutResult(status -> {
            Invoice invoice = invoiceRepository.findById(new InvoiceId(invoiceId))
                    .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

            InvoiceStatus previousStatus = invoice.getStatus();
            invoice.markAsValidated();

            if (previousStatus != invoice.getStatus()) {
                invoiceRepository.save(invoice);
            }
        });
    }
}