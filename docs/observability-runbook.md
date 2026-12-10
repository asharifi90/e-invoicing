# E-Invoicing Platform — Observability & Incident Runbook

End-to-end observability verification across all 4 microservices (`invoice-service`, `validation-invoice`, `approval-service`, `payment-service`) built on **Google's Four Golden Signals** and **OpenTelemetry distributed tracing**.

## Phase 0: Foundation (Metrics, Tracing & Scraping Across All 4 Services)
- [x] **0.1 Uniform Actuator & OpenTelemetry Config:** All 4 services expose `/actuator/prometheus`, attach `application` / `service` tags, export OTLP traces to Jaeger (`http://localhost:4318/v1/traces` with `management.tracing.sampling.probability=1.0` locally), and include `[${spring.application.name},%X{traceId},%X{spanId}]` in console log patterns.
- [x] **0.2 End-to-End W3C `traceparent` Propagation:** Every service using a Transactional Outbox injects `traceparent` into PostgreSQL `outbox_events` on save and extracts it into a child `kafka.publish` span in its outbox poller.
- [x] **0.3 Prometheus Scrape Targets (`UP`):** Verified on `http://localhost:9090/targets` that all 5 scrape jobs (`invoice-service:8080`, `validation-invoice:8081`, `approval-service:8082`, `payment-service:8083`, `kafka-exporter:9308`) are `UP`.

## Phase 1: Signal 1 — Traffic (Throughput & Lifecycle Volume)
- [x] **1.1 API Ingress Rate:** Incoming `POST /api/invoices` requests/sec in `invoice-service` (`http_server_requests_seconds_count`).
- [x] **1.2 Kafka Event Consumption Rate:** Consumed events/sec across all 4 services (`spring_kafka_listener_seconds_count`).
- [x] **1.3 Outbox Publish Throughput:** Published outbox events/sec across services (`outbox_published_total`).
- [x] **1.4 Business Lifecycle Distribution:** Live invoice counts per state (`RECEIVED`, `VALIDATED`, `PENDING_APPROVAL`, `APPROVED`, `PAID`, `PAYMENT_FAILED`) via `invoice_status_count` in `invoice-service`.

## Phase 2: Signal 2 — Latency (Speed & Bottlenecks)
- [x] **2.1 End-to-End Invoice Processing Latency:** p95 and average duration from invoice creation to final payment outcome (`invoice_e2e_duration_seconds_bucket`) with exemplars enabled.
- [x] **2.2 Kafka Listener Processing Latency:** p95 consumer processing time across all 4 services (`spring_kafka_listener_seconds_bucket`).
- [x] **2.3 Outbox Batch Latency:** p95 outbox polling and Kafka publish batch duration (`outbox_batch_duration_seconds_bucket`).
- [x] **2.4 External Gateway & DB Acquire Latency:** p95 latency for external payment gateway calls (`resilience4j_circuitbreaker_calls_seconds_bucket`) and PostgreSQL HikariCP connection acquisition (`hikaricp_connections_acquire_seconds_bucket`).

## Phase 3: Signal 3 — Errors (Technical & Business Failures)
- [x] **3.1 Dead Letter Topic (`.DLT`) Counter:** Total messages routed to `.DLT` topics (`kafka_topic_partition_current_offset{topic=~".*\\.DLT"}`), verified with malformed JSON payloads in `outbox_events`.
- [x] **3.2 Outbox Publish Failures:** Failed outbox publish attempts per service (`outbox_published_failed_total`).
- [x] **3.3 Payment Gateway & Resilience4j Failures:** Failed/timed-out external gateway calls (`resilience4j_circuitbreaker_calls_seconds_count{kind="failed"}` and `payment_attempts_total`).
- [x] **3.4 HTTP 5xx Error Rate:** Server errors on `invoice-service` (`http_server_requests_seconds_count{status=~"5.."}`).

## Phase 4: Signal 4 — Saturation (Backlogs, Queues & Circuit Breakers)
- [x] **4.1 Database Outbox Backlog:** Unpublished rows waiting in PostgreSQL per service (`outbox_unpublished`).
- [x] **4.2 Kafka Consumer Lag:** Unprocessed messages per consumer group and topic (`kafka_consumergroup_lag` via `kafka-exporter`).
- [x] **4.3 PostgreSQL Connection Pool Saturation:** Waiting threads (`hikaricp_connections_pending`) and active connections (`hikaricp_connections_active`).
- [x] **4.4 Circuit Breaker State:** Live Resilience4j state (`CLOSED`, `OPEN`, `HALF_OPEN`) via `resilience4j_circuitbreaker_state` on `payment-service`.

## Phase 5: Dashboards, Correlation & Incident Drill
- [x] **5.1 Unified 4-Row Grafana Dashboard:** Provisioned `platform-overview.json` organized into 4 rows: **Traffic**, **Latency**, **Errors**, and **Saturation**.
- [x] **5.2 Exemplars Link (`Grafana -> Jaeger`):** Configured the Prometheus datasource in Grafana with case-sensitive label name `TraceID` linking directly to `http://localhost:16686/trace/${__value.raw}`.
- [x] **5.3 Happy-Path Trace Verification:** Verified in Jaeger that a single `traceId` connects `invoice-service -> Outbox -> validation-invoice -> approval-service -> payment-service -> invoice-service`.
- [x] **5.4 Failure & Slow-Provider Incident Drill (`Metrics -> Traces -> Logs`):** Triggered slow/failing payment gateway mode, observed latency and gateway error spikes in Grafana, pivoted via the `TraceID` exemplar diamond into Jaeger to isolate the slow `payment-service` span, and filtered service logs by `traceId` to inspect the exact failure and `invoiceId`.