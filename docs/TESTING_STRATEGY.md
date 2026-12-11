# Testing & CI Strategy

This document defines how we verify business invariants, asynchronous messaging, and failure resilience across all 4 microservices (`invoice-service`, `validation-invoice`, `approval-service`, `payment-service`).

Each test maps directly to a scenario ID in [Failure Modes & Production Resilience Catalogue](FAILURE_MODES.md).

---

## 1. Testing Pyramid & Principles

| Layer | Tools | Scope | Speed |
| :--- | :--- | :--- | :--- |
| **Unit Tests** | JUnit 5, Mockito, AssertJ | Domain state transitions, validation rules, approval thresholds, Resilience4j fallbacks | Fast (< 1s, no Docker) |
| **Integration Tests** | `@SpringBootTest`, Testcontainers (PostgreSQL + Kafka) | Transactional Outbox atomicity, Kafka serialization, consumer idempotency, DLT routing | Medium (~15–30s, isolated containers) |
| **CI Pipeline** | GitHub Actions (`mvn -B clean test`) | Automated verification on every push and pull request | Automated gate |

---

## 2. Verification Checklist (Linked to `FAILURE_MODES.md`)

### Phase A: Core Pipeline & Outbox (Existing)
- [x] **O1 — Transactional Outbox Publish (`OutboxKafkaIntegrationTest`):** Saving an invoice persists an `outbox_events` row in the same DB transaction, publishes to Kafka, and marks the row as published.
- [x] **CI Determinism:** Background `@Scheduled` polling is disabled in integration tests (`spring.task.scheduling.enabled=false`) and assertions match specific `invoiceId` records to prevent race conditions on shared Kafka brokers.

### Phase B: High-Priority Resilience & Domain Tests (Next)
- [x] **S1 & S2 — Payment Outcome Listeners (Unit / IT):** Consuming `payment.succeeded` transitions the invoice to `PAID`; consuming `payment.failed` transitions it to `PAYMENT_FAILED`.
- [x] **S3 & S6 — Stale Event & State Machine Guards (Unit):** A late `payment.failed` event never overwrites an invoice that is already `PAID`, and illegal status jumps throw a domain exception.
- [x] **$1 — Payment Idempotency (Integration):** Publishing the same `invoice.approved` event twice triggers only **one** external payment attempt (`payment_attempt` unique guard).
- [x] **$7 / V1 — Poison Pill to Dead Letter Topic (Integration):** Sending malformed JSON to a Kafka consumer routes the message to its `.DLT` topic without blocking subsequent valid invoices.
- [x] **P2 — Duplicate Invoice Number Guard (Integration):** Submitting two `POST /api/invoices` requests with the same `invoiceNumber` rejects the duplicate cleanly without creating a second outbox event.
- [x] **P5 — HTTP Idempotency-Key & Payload Mismatch (`invoice-service`):** Replaying the same `Idempotency-Key` returns `200 OK` without duplicate outbox events, while reusing the key with a modified payload returns `409 Conflict`.
- [x] **V5 — Auto-Approval Threshold Boundaries (`ApprovalPolicyTest`):** Unit tests verify exact boundary amounts (`999.99` auto-approved vs. `1000.00` manual approval).
- [x] **$2 / $6 — Payment Provider Fallback (`ResilientPaymentGatewaySpringTest`):** Verifies Resilience4j triggers the fallback cleanly and returns a structured failure result when the downstream payment provider throws an exception.

---

## 3. Running the Test Suite Locally

```bash
# Run all unit and Testcontainers integration tests across all 4 modules
mvn -B clean test
