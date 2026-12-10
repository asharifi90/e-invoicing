# Failure modes & production resilience catalogue

This document lists **how the e-invoicing platform can fail in production**, what we already mitigate in the codebase, and what we deliberately defer as future target improvements.

It is written for reviewers, interviewers, and future design work: every mitigation has an engineering cost. For test execution details and incident verification procedures, see:
- [Testing & CI Strategy](TESTING_STRATEGY.md)
- [Observability & Incident Runbook](OBSERVABILITY_RUNBOOK.md)

---

## End-to-end flow

```text
Client
  → POST /api/auth/login                         (JWT)
  → POST /api/invoices                           (invoice-service)
  → DB + transactional outbox
  → Kafka: invoice.received
  → validation-invoice → invoice.validated | invoice.rejected
  → approval-service   → invoice.approved | invoice.approval-required
  → payment-service    → payment.succeeded | payment.failed
  → invoice-service    → status PAID | PAYMENT_FAILED
```

**Correct payment reactions (do not invert):**

| Event | Invoice status |
|-------|----------------|
| `payment.succeeded` | `PAID` |
| `payment.failed` | `PAYMENT_FAILED` |

---

## Legend

| Column | Meaning |
|--------|---------|
| **ID** | Stable reference for tests, metrics, and tickets |
| **Already** | Mitigation or telemetry present in the current codebase |
| **Target solution** | Production-grade direction |

---

## 1. Intake & API (`invoice-service`)

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **P1** | PostgreSQL unavailable on `POST /api/invoices` | 5xx / connection errors | No intake | Fail fast with error + HikariCP metrics (`hikaricp_connections_pending`) | Health checks, client retry with backoff; optional maintenance mode |
| **P2** | Concurrent create with same `invoiceNumber` | Unique constraint / race | Duplicate invoice risk | Business check (`existsByInvoiceNumber` at app level) | DB unique constraint + clear `409 Conflict` response |
| **P3** | Missing / invalid / expired JWT | 401 / 403 | Unauthorized intake | Spring Security + JWT filter chain | Keep; rate-limit `/api/auth/login`; short-lived tokens |
| **P4** | Invalid or oversized payload | 400 / resource pressure | Bad data or light DoS | Jakarta Bean Validation (partial) | Strict DTO validation + max request payload size |
| **P5** | Client retries after timeout while server already committed | Duplicate intake attempts | Duplicate business records | Partial (invoice number business check) | Technical HTTP `Idempotency-Key` header on `POST /api/invoices` |
| **P6** | Process crash after DB commit, before HTTP response | Client retries | Same as P5 | Partial | `Idempotency-Key` store + safe idempotent retries |

---

## 2. Dual-write: business data vs events (outbox)

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **O1** | Invoice saved, Kafka publish never happens (crash / broker down) | Row in `invoices`, nothing on `invoice.received` | Invoice stuck, never validated | **Transactional outbox** (`outbox_events`) on invoice intake | Keep outbox; alert on unpublished age |
| **O2** | Outbox publisher fails repeatedly on one row | One invoice never moves | Silent stuck item | Poll/publish path + `outbox_published_failed_total` metric | Poison outbox row quarantine + alert on `outbox_stuck_age` |
| **O3** | At-least-once publish of `invoice.received` | Duplicate messages | Double validation work | At-least-once delivery accepted | Consumer idempotency by `invoiceId` / `eventId` |
| **O4** | Outbox backlog grows under load | Rising lag | Delayed validation/approval/payment | `outbox_unpublished` backlog metric instrumented | Publisher batch scaling, DB indexes, lag alerts |

---

## 3. Validation & approval consumers

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **V1** | Poison / invalid JSON on `invoice.received` | Consumer errors, possible partition lag | Validation stalled | Listener error handling (varies) | **DLQ** (`invoice.received.DLT`) after $N$ retries + `.DLT` offset metric |
| **V2** | Poison message on `invoice.validated` | Approval stalled | Same as V1 | — | **DLQ** (`invoice.validated.DLT`) |
| **V3** | Consumer crash mid-handler, offset not committed | Redelivery | Duplicate side effects | — | Idempotent event handlers |
| **V4** | Publish `validated` then crash before offset commit | Duplicate downstream events | Duplicate approval attempts | — | Idempotent approval + transactional outbox on outbound events |
| **V5** | Wrong auto-approval threshold config | Too many manual / too many auto | Ops cost or risk | Policy in code/config | Externalized threshold config + boundary checks |
| **V6** | Manual approval without strong authorization | Unauthorized approve | Fraud risk | JWT on API (scope depends on config) | Role `APPROVER` + audit log |

---

## 4. Payment & provider (money path)

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **$1** | Kafka redelivers `invoice.approved` | Second charge attempt | **Double charge** | **DB idempotency** (`payment_attempt`) | Keep durable store; unique key; forbid in-memory store in prod |
| **$2** | Provider throws / returns failure | Failed payment event | Invoice not paid | Resilience4j + `payment.failed` + `payment_attempts_total` | Keep; alert on elevated failure rate |
| **$3** | Provider slow / timeout | Thread blocked, lag, or fallback | Delay or false failure | TimeLimiter / retry / CB + gateway latency p95 metric | Explicit timeouts + **reconciliation** for ambiguous outcomes |
| **$4** | Timeout but provider **actually charged** | Local FAILED, money taken | Accounting mismatch | Not fully solved | PSP idempotency key + periodic reconciliation job |
| **$5** | Charge OK, crash before `payment.succeeded` publish | Invoice stays APPROVED | Wrong status | In-process Kafka publish | **Transactional outbox** for payment result events |
| **$6** | Circuit open for long period | All charges fail fast | Payment backlog | CB + fallback + `resilience4j_circuitbreaker_state` metric | Alert on `OPEN` state; scheduled retry of eligible `PAYMENT_FAILED` |
| **$7** | DLQ fill on `invoice.approved.DLT` | Messages not processed | Manual ops debt | **DLQ configured** for payment listener + `.DLT` metric | Alert on DLT depth + replay runbook |
| **$8** | In-memory idempotency used in multi-instance / restart | Lost state | Double charge risk | JPA store exists | **Prod profile: JPA only** (fail fast if in-memory configured) |

---

## 5. Saga / invoice lifecycle

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **S1** | `payment.succeeded` consumed | Status → `PAID` | Happy path | **PaymentSucceededListener** | Keep; idempotent mark paid |
| **S2** | `payment.failed` consumed | Status → `PAYMENT_FAILED` | Visible failure | **PaymentFailedListener** | Keep; idempotent mark failed |
| **S3** | Stale `payment.failed` after already `PAID` | Status overwritten or error | Serious inconsistency | Domain rules (verify) | **Ignore failed if already `PAID`**; never downgrade |
| **S4** | Stale `payment.succeeded` after `PAYMENT_FAILED` | Unexpected `PAID` | Policy choice | Verify domain | Explicit policy (allow repair vs reject) |
| **S5** | `payment.*` never consumed | Stuck `APPROVED` | Ops blind spot | `invoice_status_count` per status instrumented | Alert when `APPROVED` age exceeds $N$ minutes |
| **S6** | Illegal domain transition | Exception / corrupt state | Inconsistency | Domain methods | Strict aggregate state machine invariants |

This choreography **is** a saga style (choreography, not orchestrator): each service reacts to domain events; compensation is limited (status to `PAYMENT_FAILED` rather than a full reverse approval chain).

---

## 6. Platform & infrastructure

| ID | Scenario | Symptom | Business impact | Already | Target solution |
|----|----------|---------|-----------------|---------|-----------------|
| **I1** | Disk full / DB out of connections | Write failures | Intake down | HikariCP pool metrics (`hikaricp_connections_*`) | Pool saturation alerts + runbook |
| **I2** | Kafka unavailable sustained | Outbox backlog, consumer idle | Pipeline freeze | Outbox protects publish side + consumer lag metrics | Multi-AZ broker (ops); lag & outbox alerts |
| **I3** | OOM / CPU exhaustion | Restarts, rebalancing | Instability | JVM metrics exposed via Actuator | Container resource limits + JVM alerts |
| **I4** | Wrong config / missing secret at boot | App crash loop | Deploy outage | Local properties | Fail fast; no silent defaults for production secrets |
| **I5** | Clock skew | JWT / timeouts flaky | Intermittent auth | — | NTP synchronization (ops) |

---

## 7. Security

| ID | Scenario | Impact | Already | Target solution |
|----|----------|--------|---------|-----------------|
| **X1** | Secrets committed to Git | Credential leak | Placeholders in Bicep/docs | Secret scanning; credential rotation runbook |
| **X2** | Open approve/pay endpoints | Fraud | JWT on intake | Method-level security / RBAC roles |
| **X3** | Log injection / sensitive data in logs | Leak / noise | Structured MDC logging (`traceId`, `spanId`) | Redact sensitive fields; enforce JSON logging in prod |

---

## Already implemented (summary)

| Area | Mechanism |
|------|-----------|
| Dual-write intake | Transactional outbox (`outbox_events`) |
| Payment duplicates | `payment_attempt` + `tryBegin` / mark `succeeded` \| `failed` |
| Provider instability | Resilience4j (retry, circuit breaker, time limiter, fallback) |
| Poison `invoice.approved` | Dead Letter Topic (`invoice.approved.DLT`) |
| Distributed tracing | End-to-end OpenTelemetry W3C `traceparent` propagation across HTTP, Outbox, and Kafka (Jaeger) |
| Metrics & dashboards | Spring Boot Actuator + Micrometer + Prometheus + Grafana Four Golden Signals dashboard & Exemplars |
| Payment → invoice state | `payment.succeeded` → `PAID`, `payment.failed` → `PAYMENT_FAILED` |
| Cloud target | Azure Bicep App Service skeleton (not live deployed by default) |

---

## Priority backlog (resilience beyond tests)

Ordered by production risk vs. effort:

1. **DLQ** on validation and approval listeners (same pattern as payment).
2. **Consumer idempotency** for `invoice.received` / `invoice.validated` (and payment result listeners).
3. **Domain guards** for stale payment events (especially preventing `PAID` → `PAYMENT_FAILED` downgrades).
4. **Outbox** for `payment.succeeded` / `payment.failed` publish path.
5. **HTTP `Idempotency-Key`** on `POST /api/invoices`.
6. **Prod profile** enforcing JPA idempotency store (forbidding in-memory fallback).
7. **Reconciliation job** for `APPROVED`-too-long invoices and ambiguous provider timeouts.
8. **Proactive alerting & centralized logging** (Grafana Alerting + Loki).

---

## What we do not claim yet

- Full chaos engineering suite in CI on every PR (cost/time).
- Real external PSP contract tests.
- Multi-region active-active failover drills.

---

## Document control

| | |
|--|--|
| **Status** | Living catalogue — update when mitigations ship |
| **Related code** | `invoice-service` outbox, `payment-service` idempotency & Resilience4j, DLQ config, payment listeners |
| **Related docs** | [Testing & CI Strategy](TESTING_STRATEGY.md), [Observability & Incident Runbook](OBSERVABILITY_RUNBOOK.md) |
| **Related infra** | `docker-compose.yml`, `observability/`, `infra/azure/`, GitHub Actions CI |

When a backlog item is implemented, move it from **Target solution** to **Already** and add the corresponding verification case in [Testing & CI Strategy](TESTING_STRATEGY.md).