package com.einvoicing.payment.adapter.out.messaging;

import com.einvoicing.payment.adapter.out.persistence.entity.OutboxEventEntity;
import com.einvoicing.payment.adapter.out.persistence.repository.OutboxEventJpaRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class OutboxPublisherJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisherJob.class);
    private static final int BATCH_SIZE = 250;

    private final OutboxEventJpaRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final MeterRegistry meterRegistry;
    private final AtomicLong unpublishedCount = new AtomicLong();
    private final Counter publishedCounter;
    private final Counter failedCounter;
    private final Timer batchDurationTimer;
    private final Propagator propagator;
    private final Tracer tracer;
    private final TransactionTemplate transactionTemplate;

    public OutboxPublisherJob(OutboxEventJpaRepository repository,
                              KafkaTemplate<String, String> kafkaTemplate,
                              MeterRegistry meterRegistry,
                              Propagator propagator,
                              Tracer tracer,
                              TransactionTemplate transactionTemplate) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
        this.meterRegistry = meterRegistry;
        this.propagator = propagator;
        this.tracer = tracer;
        this.transactionTemplate = transactionTemplate;

        Gauge.builder("outbox.unpublished", unpublishedCount, AtomicLong::get)
                .description("Unpublished payment outbox events")
                .register(meterRegistry);

        this.publishedCounter = Counter.builder("outbox.published")
                .description("Total published payment outbox events")
                .register(meterRegistry);

        this.failedCounter = Counter.builder("outbox.published.failed")
                .description("Total failed payment outbox publish attempts")
                .register(meterRegistry);

        this.batchDurationTimer = Timer.builder("outbox.batch.duration")
                .description("Duration of processing and publishing a payment outbox batch")
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    @Scheduled(fixedDelay = 500)
    public void publishPending() {
        unpublishedCount.set(repository.countByPublishedAtIsNull());

        Timer.Sample batchSample = Timer.start(meterRegistry);
        AtomicBoolean batchProcessed = new AtomicBoolean(false);

        try {
            Integer published = transactionTemplate.execute(status -> {
                List<OutboxEventEntity> batch = repository.lockNextBatch(BATCH_SIZE);
                if (batch.isEmpty()) {
                    return 0;
                }
                batchProcessed.set(true);

                record InFlightEvent(OutboxEventEntity entity, Span span, CompletableFuture<?> future) {
                }
                List<InFlightEvent> inFlight = new ArrayList<>(batch.size());

                for (OutboxEventEntity event : batch) {
                    String topic = event.getTopic();
                    String tp = event.getTraceParent();

                    Span span = (tp != null && !tp.isBlank())
                            ? propagator.extract(Map.of("traceparent", tp), Map::get).name("kafka.publish").start()
                            : tracer.nextSpan().name("kafka.publish").start();

                    try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
                        span.tag("kafka.topic", topic);
                        ProducerRecord<String, String> record =
                                new ProducerRecord<>(topic, event.getId().toString(), event.getPayload());

                        CompletableFuture<?> future = kafkaTemplate.send(record);
                        inFlight.add(new InFlightEvent(event, span, future));
                    } catch (Exception e) {
                        failedCounter.increment();
                        span.error(e);
                        span.end();
                        log.warn("Failed to enqueue outbox event id={}: {}", event.getId(), e.getMessage());
                    }
                }

                try {
                    CompletableFuture.allOf(
                            inFlight.stream().map(InFlightEvent::future).toArray(CompletableFuture[]::new)
                    ).get(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    log.warn("Batch wait interrupted or timed out: {}", e.getMessage());
                }

                List<UUID> succeededIds = new ArrayList<>(inFlight.size());
                for (InFlightEvent item : inFlight) {
                    try {
                        if (item.future().isDone() && !item.future().isCompletedExceptionally()) {
                            succeededIds.add(item.entity().getId());
                        } else {
                            failedCounter.increment();
                            item.span().error(new RuntimeException("Kafka publish failed or timed out"));
                        }
                    } finally {
                        item.span().end();
                    }
                }

                if (!succeededIds.isEmpty()) {
                    repository.markPublishedByIds(succeededIds, Instant.now());
                }
                return succeededIds.size();
            });

            if (published != null && published > 0) {
                publishedCounter.increment(published);
            }
        } finally {
            if (batchProcessed.get()) {
                batchSample.stop(batchDurationTimer);
            }
        }
    }
}