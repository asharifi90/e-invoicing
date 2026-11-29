package com.einvoicing.invoice.adapter.in.messaging;

import com.einvoicing.invoice.application.port.in.MarkInvoiceApprovedUseCase;
import com.einvoicing.invoice.domain.event.InvoiceApprovedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InvoiceApprovedListener {

    private static final Logger log = LoggerFactory.getLogger(InvoiceApprovedListener.class);

    private final MarkInvoiceApprovedUseCase markInvoiceApprovedUseCase;
    private final KafkaEventDeserializer deserializer;

    public InvoiceApprovedListener(MarkInvoiceApprovedUseCase markInvoiceApprovedUseCase,
                                   KafkaEventDeserializer deserializer) {
        this.markInvoiceApprovedUseCase = markInvoiceApprovedUseCase;
        this.deserializer = deserializer;
    }

    @KafkaListener(
            topics = "invoice.approved",
            groupId = "invoice-service-invoice-approved",
            containerFactory = "kafkaListenerContainerFactory")
    public void onMessage(String message) {
        InvoiceApprovedEvent event;
        try {
            event = deserializer.deserialize(message, InvoiceApprovedEvent.class);
        } catch (Exception e) {
            log.error("Failed to deserialize invoice.approved: {}", message, e);
            throw new IllegalArgumentException("Invalid invoice.approved message", e);
        }
        log.info("Received invoice.approved for invoice {}", event.getInvoiceId());
        markInvoiceApprovedUseCase.markApproved(event.getInvoiceId());
    }
}