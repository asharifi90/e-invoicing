package com.einvoicing.invoice.adapter.out.observability;

import com.einvoicing.invoice.adapter.out.persistence.repository.SpringDataInvoiceRepository;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class InvoiceStatusMetrics {

    private static final Logger log = LoggerFactory.getLogger(InvoiceStatusMetrics.class);

    private final SpringDataInvoiceRepository repository;
    private final Map<InvoiceStatus, AtomicLong> counters = new EnumMap<>(InvoiceStatus.class);

    public InvoiceStatusMetrics(SpringDataInvoiceRepository repository, MeterRegistry meterRegistry) {
        this.repository = repository;

        for (InvoiceStatus status : InvoiceStatus.values()) {
            AtomicLong counter = new AtomicLong(0L);
            counters.put(status, counter);

            Gauge.builder("invoice.status.count", counter, AtomicLong::get)
                    .description("Current number of invoices per lifecycle status")
                    .tag("status", status.name())
                    .register(meterRegistry);
        }
    }

    @Scheduled(fixedDelay = 5000)
    public void refreshCounts() {
        try {
            Map<InvoiceStatus, Long> latest = new EnumMap<>(InvoiceStatus.class);
            for (SpringDataInvoiceRepository.StatusCount row : repository.countGroupedByStatus()) {
                latest.put(row.getStatus(), row.getTotal());
            }

            counters.forEach((status, counter) -> counter.set(latest.getOrDefault(status, 0L)));
        } catch (Exception e) {
            log.warn("Failed to refresh invoice status gauges: {}", e.getMessage());
        }
    }
}