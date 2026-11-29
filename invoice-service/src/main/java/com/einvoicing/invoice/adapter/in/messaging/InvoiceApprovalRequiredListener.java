package com.einvoicing.invoice.adapter.in.messaging;

import com.einvoicing.invoice.application.port.in.MarkInvoiceWaitingApprovalUseCase;
import com.einvoicing.invoice.domain.event.InvoiceApprovalRequiredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InvoiceApprovalRequiredListener {

    private static final Logger log = LoggerFactory.getLogger(InvoiceApprovalRequiredListener.class);

    private final MarkInvoiceWaitingApprovalUseCase markInvoiceWaitingApprovalUseCase;
    private final KafkaEventDeserializer deserializer;

    public InvoiceApprovalRequiredListener(MarkInvoiceWaitingApprovalUseCase markInvoiceWaitingApprovalUseCase,
                                           KafkaEventDeserializer deserializer) {
        this.markInvoiceWaitingApprovalUseCase = markInvoiceWaitingApprovalUseCase;
        this.deserializer = deserializer;
    }

    @KafkaListener(
            topics = "invoice.not.approved",
            groupId = "invoice-service-invoice-not-approved",
            containerFactory = "kafkaListenerContainerFactory")
    public void onMessage(String message) {
        InvoiceApprovalRequiredEvent event;
        try {
            event = deserializer.deserialize(message, InvoiceApprovalRequiredEvent.class);
        } catch (Exception e) {
            log.error("Failed to deserialize invoice.not.approved: {}", message, e);
            throw new IllegalArgumentException("Invalid invoice.not.approved message", e);
        }
        log.info("Received invoice.not.approved for invoice {}", event.getInvoiceId());
        markInvoiceWaitingApprovalUseCase.markWaitingApproval(event.getInvoiceId());
    }
}