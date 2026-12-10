package com.einvoicing.invoice.adapter.in.messaging;

import com.einvoicing.invoice.AbstractIntegrationTest;
import com.einvoicing.invoice.adapter.out.persistence.entity.InvoiceJpaEntity;
import com.einvoicing.invoice.adapter.out.persistence.repository.IdempotencyRequestJpaRepository;
import com.einvoicing.invoice.adapter.out.persistence.repository.OutboxInvoiceRepository;
import com.einvoicing.invoice.adapter.out.persistence.repository.SpringDataInvoiceRepository;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class InvoiceStatusLifecycleIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private SpringDataInvoiceRepository invoiceRepository;

    @Autowired
    private OutboxInvoiceRepository outboxRepository;

    @Autowired
    private IdempotencyRequestJpaRepository idempotencyRepository;

    @BeforeEach
    void cleanUp() {
        idempotencyRepository.deleteAll();
        outboxRepository.deleteAll();
        invoiceRepository.deleteAll();
    }

    @Test
    void fullAsyncLifecycle_shouldProgressInvoiceFromReceivedToPaid() {
        UUID invoiceId = UUID.randomUUID();
        saveReceivedInvoice(invoiceId, "INV-LIFE-001");

        // 1. Validated
        kafkaTemplate.send("invoice.validated", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-LIFE-001"}
                """.formatted(invoiceId));
        awaitStatus(invoiceId, "VALIDATED");

        // 2. Manual approval required (>= 1000 EUR)
        kafkaTemplate.send("invoice.not.approved", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-LIFE-001"}
                """.formatted(invoiceId));
        awaitStatus(invoiceId, "WAITING_APPROVAL");

        // 3. Approved
        kafkaTemplate.send("invoice.approved", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-LIFE-001"}
                """.formatted(invoiceId));
        awaitStatus(invoiceId, "APPROVED");

        // 4. Payment succeeded
        kafkaTemplate.send("payment.succeeded", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-LIFE-001","amount":1500.00,"currency":"EUR","providerReference":"SIM-999"}
                """.formatted(invoiceId));
        awaitStatus(invoiceId, "PAID");
    }

    @Test
    void outOfOrderLateValidatedEvent_shouldNotDowngradePaidInvoice() {
        UUID invoiceId = UUID.randomUUID();
        saveApprovedInvoice(invoiceId, "INV-OOO-001");

        kafkaTemplate.send("payment.succeeded", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-OOO-001","amount":1500.00,"currency":"EUR","providerReference":"SIM-777"}
                """.formatted(invoiceId));
        awaitStatus(invoiceId, "PAID");

        kafkaTemplate.send("invoice.validated", invoiceId.toString(),
                """
                {"invoiceId":"%s","invoiceNumber":"INV-OOO-001"}
                """.formatted(invoiceId));

        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(4))
                .untilAsserted(() -> {
                    InvoiceJpaEntity entity = invoiceRepository.findById(invoiceId).orElseThrow();
                    assertThat(entity.getStatus()).isEqualTo("PAID");
                });
    }

    @Test
    void poisonMessageOnValidatedTopic_shouldRouteToDeadLetterTopic() {
        Map<String, Object> consumerProps = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-verifier-" + UUID.randomUUID(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, true,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        );

        try (Consumer<String, String> dltConsumer = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer()).createConsumer()) {

            dltConsumer.subscribe(List.of("invoice.validated.DLT"));

            String poisonPayload = "{invalid-json-payload";
            kafkaTemplate.send("invoice.validated", "bad-key", poisonPayload);

            // DefaultErrorHandler doet 2 retries met 1s backoff voordat hij naar .DLT publiceert
            ConsumerRecord<String, String> dltRecord =
                    KafkaTestUtils.getSingleRecord(dltConsumer, "invoice.validated.DLT", Duration.ofSeconds(15));

            assertThat(dltRecord.value()).isEqualTo(poisonPayload);
        }
    }

    private void awaitStatus(UUID invoiceId, String expectedStatus) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            InvoiceJpaEntity entity = invoiceRepository.findById(invoiceId).orElseThrow();
            assertThat(entity.getStatus()).isEqualTo(expectedStatus);
        });
    }

    private void saveReceivedInvoice(UUID id, String invoiceNumber) {
        InvoiceJpaEntity entity = new InvoiceJpaEntity();
        entity.setId(id);
        entity.setInvoiceNumber(invoiceNumber);
        entity.setSellerVatNumber("BE0123456789");
        entity.setBuyerVatNumber("BE9876543210");
        entity.setTotalAmount(new BigDecimal("1500.00"));
        entity.setCurrency("EUR");
        entity.setStatus("RECEIVED");
        entity.setReceivedAt(Instant.now());
        invoiceRepository.saveAndFlush(entity);
    }

    private void saveApprovedInvoice(UUID id, String invoiceNumber) {
        InvoiceJpaEntity entity = new InvoiceJpaEntity();
        entity.setId(id);
        entity.setInvoiceNumber(invoiceNumber);
        entity.setSellerVatNumber("BE0123456789");
        entity.setBuyerVatNumber("BE9876543210");
        entity.setTotalAmount(new BigDecimal("1500.00"));
        entity.setCurrency("EUR");
        entity.setStatus("APPROVED");
        entity.setReceivedAt(Instant.now());
        invoiceRepository.saveAndFlush(entity);
    }
}