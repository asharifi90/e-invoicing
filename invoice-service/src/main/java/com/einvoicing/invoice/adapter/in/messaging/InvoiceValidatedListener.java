package com.einvoicing.invoice.adapter.in.messaging;

import com.einvoicing.invoice.application.port.in.MarkInvoiceValidatedUseCase;
import com.einvoicing.invoice.domain.event.InvoiceValidatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InvoiceValidatedListener {

    private static final Logger log = LoggerFactory.getLogger(InvoiceValidatedListener.class);

    private final MarkInvoiceValidatedUseCase markInvoiceValidatedUseCase;
    private final KafkaEventDeserializer deserializer;

    public InvoiceValidatedListener(MarkInvoiceValidatedUseCase markInvoiceValidatedUseCase,
                                    KafkaEventDeserializer deserializer) {
        this.markInvoiceValidatedUseCase = markInvoiceValidatedUseCase;
        this.deserializer = deserializer;
    }

    @KafkaListener(
            topics = "invoice.validated",
            groupId = "invoice-service-invoice-validated",
            containerFactory = "kafkaListenerContainerFactory")
    public void onMessage(String message) {
        InvoiceValidatedEvent event;
        try {
            event = deserializer.deserialize(message, InvoiceValidatedEvent.class);
        } catch (Exception e) {
            log.error("Failed to deserialize invoice.validated: {}", message, e);
            throw new IllegalArgumentException("Invalid invoice.validated message", e);
        }
        log.info("Received invoice.validated for invoice {}", event.getInvoiceId());
        markInvoiceValidatedUseCase.markValidated(event.getInvoiceId());
    }
}