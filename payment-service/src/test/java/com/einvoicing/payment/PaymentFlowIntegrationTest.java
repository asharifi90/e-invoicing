package com.einvoicing.payment;

import com.einvoicing.payment.adapter.out.persistence.PaymentAttemptEntity;
import com.einvoicing.payment.adapter.out.persistence.PaymentAttemptJpaRepository;
import com.einvoicing.payment.adapter.out.persistence.repository.OutboxEventJpaRepository;
import com.einvoicing.payment.application.port.out.dto.PaymentAttemptStatus;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest
@ActiveProfiles("integration")
class PaymentFlowIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));

    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.0"));

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Autowired
    private PaymentAttemptJpaRepository paymentAttemptRepository;

    @Autowired
    private OutboxEventJpaRepository outboxRepository;

    @BeforeEach
    void setUp() {
        outboxRepository.deleteAll();
        paymentAttemptRepository.deleteAll();
        for (MessageListenerContainer container : listenerRegistry.getListenerContainers()) {
            ContainerTestUtils.waitForAssignment(container, 1);
        }
    }

    @Test
    void invoiceApproved_shouldChargeOnce_andPublishPaymentSucceededViaOutbox() {
        UUID invoiceId = UUID.randomUUID();
        String payload = """
                {
                  "invoiceId": "%s",
                  "invoiceNumber": "INV-PAY-001",
                  "totalAmount": 250.00,
                  "currency": "EUR"
                }
                """.formatted(invoiceId);

        Map<String, Object> consumerProps = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "pay-test-" + UUID.randomUUID(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, true,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        );

        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer()).createConsumer()) {

            consumer.subscribe(List.of("payment.succeeded"));

            kafkaTemplate.send("invoice.approved", invoiceId.toString(), payload);
            kafkaTemplate.send("invoice.approved", invoiceId.toString(), payload);

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                var attemptOpt = paymentAttemptRepository.findById(invoiceId);
                assertThat(attemptOpt).isPresent();
                PaymentAttemptEntity attempt = attemptOpt.get();
                assertThat(attempt.getStatus()).isEqualTo(PaymentAttemptStatus.SUCCEEDED);
                assertThat(attempt.getProviderReference()).startsWith("SIM-");
            });

            var records = KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(10));
            assertThat(records.count())
                    .withFailMessage("Verwachtte 1 bericht op payment.succeeded, maar kreeg er %d", records.count())
                    .isEqualTo(1);

            ConsumerRecord<String, String> record = records.iterator().next();
            assertThat(record.value()).contains(invoiceId.toString());
            assertThat(paymentAttemptRepository.count()).isEqualTo(1);
        }
    }

    @Test
    void invalidJson_shouldRouteImmediatelyToDlt_withoutRetries() throws Exception {
        String invalidPayload = "{invalid-json-payload";
        String key = UUID.randomUUID().toString();

        try (KafkaConsumer<String, String> dltConsumer = createDltConsumer()) {
            dltConsumer.subscribe(Collections.singletonList("invoice.approved.DLT"));
            dltConsumer.poll(Duration.ofMillis(200));

            long startNanos = System.nanoTime();
            kafkaTemplate.send("invoice.approved", key, invalidPayload).get();

            ConsumerRecord<String, String> dltRecord = pollSingleRecord(dltConsumer, Duration.ofSeconds(5));
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

            assertThat(dltRecord).isNotNull();
            assertThat(dltRecord.key()).isEqualTo(key);
            assertThat(dltRecord.value()).isEqualTo(invalidPayload);

            assertThat(elapsedMs).isLessThan(1500L);

            Header originalTopic = dltRecord.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC);
            Header exceptionMessage = dltRecord.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE);

            assertThat(originalTopic).isNotNull();
            assertThat(new String(originalTopic.value(), StandardCharsets.UTF_8)).isEqualTo("invoice.approved");
            assertThat(exceptionMessage).isNotNull();
            assertThat(new String(exceptionMessage.value(), StandardCharsets.UTF_8)).isNotBlank();
        }
    }

    private KafkaConsumer<String, String> createDltConsumer() {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-test-consumer-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class
        );
        return new KafkaConsumer<>(props);
    }

    private ConsumerRecord<String, String> pollSingleRecord(
            KafkaConsumer<String, String> consumer, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(200));
            if (!records.isEmpty()) {
                return records.iterator().next();
            }
        }
        return null;
    }
}