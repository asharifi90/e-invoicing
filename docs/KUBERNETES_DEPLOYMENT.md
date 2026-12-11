# Kubernetes, OpenShift & Helm Deployment Guide

Document-driven checklist for packaging and running the 4 `e-invoicing` microservices (`invoice-service`, `validation-invoice`, `approval-service`, `payment-service`) on Kubernetes and Red Hat OpenShift using Helm.

---

## Phase 0: Local Cluster & CLI Setup
- [ ] **0.1 Install Tools:** `kubectl`, `helm`, and `kind` (or `minikube`) installed and verified locally.
- [ ] **0.2 Start Local Cluster:** Local Kubernetes cluster running (`kind create cluster --name einvoicing`).

## Phase 1: OpenShift-Compatible Containers & Spring Health Probes
- [ ] **1.1 Multi-Stage Non-Root Dockerfiles:** All 4 services build a slim Java 21 JRE image running as non-root (`USER 1001`) so containers satisfy Red Hat OpenShift security constraints (`restricted-v2` SCC).
- [ ] **1.2 Actuator Probes Enabled:** `management.endpoint.health.probes.enabled=true` configured so `/actuator/health/liveness` and `/actuator/health/readiness` are exposed.
- [ ] **1.3 Local Images Loaded:** Docker images built and loaded into the local Kind/Minikube cluster.

## Phase 2: Helm Chart Structure (`helm/einvoicing/`)
- [ ] **2.1 Chart Metadata & Values:** `Chart.yaml` and centralized `values.yaml` defining image tags, replica counts, JVM memory limits, and service ports (`8080`–`8083`).
- [ ] **2.2 Externalized Configuration:** `ConfigMap` for non-sensitive settings (Kafka bootstrap servers, DB host, OTLP endpoint) and `Secret` for credentials (`DB_PASSWORD`, `JWT_SECRET`).
- [ ] **2.3 Stateful Dependencies (Local Profile):** Lightweight PostgreSQL and Kafka manifests (or subchart) enabled for self-contained local cluster verification.
- [ ] **2.4 Microservice Deployments & Services:** Kubernetes `Deployment` (with `livenessProbe`, `readinessProbe`, and resource `requests`/`limits`) and `ClusterIP` `Service` templates for all 4 services.

## Phase 3: Deployment & End-to-End Verification
- [ ] **3.1 Lint & Dry-Run:** `helm lint helm/einvoicing` and `helm template einvoicing helm/einvoicing` pass with zero errors.
- [ ] **3.2 Install Release:** `helm install einvoicing helm/einvoicing` brings all pods to `1/1 Running` (`kubectl get pods`).
- [ ] **3.3 Smoke Test via Port-Forward:** Port-forward `invoice-service` (`kubectl port-forward svc/invoice-service 8080:8080`), authenticate, submit an invoice, and verify end-to-end processing (`PAID`).
- [ ] **3.4 Proof Saved:** Terminal output / screenshot saved under `docs/images/kubernetes-pods-running.png`.

## Phase 4: Repository & Resume Wrap-Up
- [ ] **4.1 Update `README.md`:** Add the Kubernetes & Helm deployment section and link to `docs/KUBERNETES_DEPLOYMENT.md`.
- [ ] **4.2 Update Resume:** Add `Kubernetes, Helm` under DevOps skills.