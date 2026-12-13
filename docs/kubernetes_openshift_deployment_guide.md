# Kubernetes & OpenShift Deployment Guide

This platform includes a production-oriented **Helm chart** (`helm/einvoicing`) for deploying the e-invoicing microservices on **Kubernetes** and **Red Hat OpenShift**, replacing `docker-compose` for cluster environments.

## Architecture & Key Design Choices

- **Stateless vs. Stateful Separation:** Only `invoice-service` (`e_invoice`) and `payment-service` (`payment`) connect to PostgreSQL. `validation-invoice` and `approval-service` run as stateless Kafka stream processors.
- **DRY Helm Templating:** A single template (`templates/microservices.yaml`) iterates over `.Values.services` to generate each `Deployment` and `ClusterIP` `Service`, conditionally injecting database and JWT environment variables only where required.
- **OpenShift & Non-Root Security:** Multi-stage Dockerfiles build slim JRE 21 Alpine images running as numeric non-root `USER 1001` with group `0` ownership (`chmod -R g=u /app`). Combined with `runAsNonRoot: true` (and no hardcoded pod-level `runAsUser`), containers satisfy both standard Kubernetes security policies and Red Hat OpenShift's `restricted-v2` Security Context Constraint (SCC).
- **Zero-Downtime Probes:** Spring Boot Actuator exposes `/actuator/health/liveness` and `/actuator/health/readiness` so Kubernetes restarts hung JVMs and routes traffic only after PostgreSQL and Kafka connections are ready.
- **Secret Hygiene:** Non-sensitive settings live in `ConfigMap` (`einvoicing-config`). Sensitive values (`DB_USERNAME`, `DB_PASSWORD`, `APP_JWT_SECRET`) are kept blank in `values.yaml` and injected at deploy time into a Kubernetes `Secret` (`einvoicing-secret`) via an untracked `values-local.yaml` file or `--set` flags.

## Helm Chart Structure

```text
helm/einvoicing/
├── Chart.yaml                  # Chart metadata (name, version, appVersion)
├── values.yaml                 # Default ports, resource limits, image tags, and placeholders
├── values-local.yaml           # Git-ignored local secret overrides (dbPassword, jwtSecret)
└── templates/
    ├── configmap.yaml          # Kafka bootstrap servers and tracing toggle
    ├── secret.yaml             # Database credentials and JWT signing key
    ├── infra.yaml              # Optional local PostgreSQL 16 (dual-DB init) + KRaft Kafka
    └── microservices.yaml      # Deployments, Services, probes, and env injection for all 4 services
```

## Local Deployment with Kind

### 1. Create a Kind Cluster and Load Images

```bash
kind create cluster --name einvoicing

for svc in invoice-service validation-invoice approval-service payment-service; do
  docker build -t einvoicing/$svc:0.1.0 -f $svc/Dockerfile .
  kind load docker-image einvoicing/$svc:0.1.0 --name einvoicing
done
```

### 2. Configure Secrets and Install the Helm Chart

Create an untracked `helm/einvoicing/values-local.yaml` file:

```yaml
secrets:
  dbPassword: "invoicePassword"
  jwtSecret: "JwtSecretForDemoSpringSecurityIsLongEnough!"
```

Validate and install the release:

```bash
helm lint helm/einvoicing
helm upgrade --install einvoicing helm/einvoicing -f helm/einvoicing/values-local.yaml
kubectl get pods -w
```

Wait until all 6 pods (`einvoicing-postgres`, `einvoicing-kafka`, `invoice-service`, `validation-invoice`, `approval-service`, and `payment-service`) reach `1/1 Running`.

### 3. End-to-End Smoke Test (`port-forward`)

Open a tunnel to `invoice-service` in Terminal 1:

```bash
kubectl port-forward svc/invoice-service 8080:8080
```

In Terminal 2, authenticate, submit an invoice, approve it (required for amounts `>= 1000 EUR`), and verify the final `PAID` state:

```bash
# 1. Authenticate and capture JWT token
TOKEN=$(curl -s -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"demo","password":"demo123"}' | python3 -c "import sys, json; data=json.load(sys.stdin); print(data.get('token') or data.get('accessToken', ''))")

# 2. Submit invoice
INVOICE_ID=$(curl -s -X POST http://localhost:8080/api/invoices \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: k8s-test-001" \
  -d '{
    "invoiceNumber": "INV-2026-001",
    "sellerVatNumber": "BE0123456789",
    "buyerVatNumber": "BE0987654321",
    "lines": [
      {
        "description": "Backend engineering consultancy",
        "quantity": 2,
        "unitPrice": 500.00,
        "currency": "EUR"
      }
    ]
  }' | python3 -c "import sys, json; print(json.load(sys.stdin)['id'])")

# 3. Approve invoice via approval-service (port 8082)
kubectl port-forward svc/approval-service 8082:8082 >/dev/null 2>&1 &
PF_PID=$!
sleep 2
curl -s -X POST http://localhost:8082/api/approvals/$INVOICE_ID/approve
kill $PF_PID

# 4. Verify final PAID status after payment-service completes
sleep 4
curl -s http://localhost:8080/api/invoices/$INVOICE_ID \
  -H "Authorization: Bearer $TOKEN" | python3 -m json.tool
```

## Verification Proof

### All 6 Pods Running in Kind

![Kubernetes Pods Running](images/kubernetes-pods-running.png)

### End-to-End Saga Completed (`PAID`)

![Kubernetes End-to-End Invoice Paid](images/kubernetes-e2e-paid.png)