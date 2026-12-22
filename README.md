# Smart Booking

**A booking system for rooms, desks and courts where two active bookings of the same space can never
overlap, because PostgreSQL itself rejects the second one.**

[![CI](https://github.com/Anonymous2512/Smart_booking/actions/workflows/ci.yml/badge.svg)](https://github.com/Anonymous2512/Smart_booking/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Users search spaces, see availability in the space's own time zone, hold a slot for a few minutes,
confirm it, cancel it, or join a waitlist for a taken slot. Admins manage spaces, opening hours,
closures and booking rules, and can see every booking and an audit log.

The no-overlap guarantee is a PostgreSQL exclusion constraint, not an application check. An
integration test sends 100 concurrent requests for the same slot and asserts exactly one `201`,
99 `409`s and no overlapping rows anywhere in the table.

## Key engineering decisions

| Problem | What the code does | Where |
|---|---|---|
| Double booking under concurrency | `EXCLUDE USING gist (resource_id WITH =, tstzrange(start_at, end_at) WITH &&)` on active bookings; a transaction-scoped advisory lock per resource keeps contention orderly | [`V4__bookings.sql`](backend/src/main/resources/db/migration/V4__bookings.sql), [`ResourceLocks.java`](backend/src/main/java/com/smartbooking/bookings/ResourceLocks.java), [`ConcurrencyIntegrationTest.java`](backend/src/test/java/com/smartbooking/bookings/ConcurrencyIntegrationTest.java) |
| Client retries creating duplicate holds | Idempotency keys stored in the same transaction as the booking; a repeated request returns the first result | [`IdempotencyService.java`](backend/src/main/java/com/smartbooking/idempotency/IdempotencyService.java) |
| Lost emails if the worker crashes | Transactional outbox: the event row commits with the booking, a relay publishes it to SQS with a DLQ, the consumer drops duplicates per event and channel | [`outbox/`](backend/src/main/java/com/smartbooking/outbox), [`NotificationConsumer.java`](backend/src/main/java/com/smartbooking/notifications/NotificationConsumer.java) |
| Freed slots going to waste | A cancellation or expired hold offers the slot to the first person on the waitlist in the same transaction | [`WaitlistService.java`](backend/src/main/java/com/smartbooking/waitlist/WaitlistService.java) |
| Stolen refresh tokens | Short-lived access tokens kept in memory; an HttpOnly refresh cookie rotates on every use, and reuse of an old token revokes the whole token family and writes an audit event | [`RefreshTokenService.java`](backend/src/main/java/com/smartbooking/auth/RefreshTokenService.java) |
| Abuse of public endpoints | Redis-backed rate limits, e.g. registration at 10 per hour per address | [`ratelimit/`](backend/src/main/java/com/smartbooking/ratelimit) |

## Stack

- **Backend:** Java 25, Spring Boot 4 (MVC, Security, Data JPA), Flyway, PostgreSQL 18, Redis 8, AWS SDK v2
- **Frontend:** React 19, TypeScript, Vite, React Router, TanStack Query, React Hook Form, Zod
- **Tests:** JUnit 5 + Testcontainers, Vitest + Testing Library + axe, Playwright, k6
- **Local infra:** Docker Compose with nginx, ElasticMQ (SQS), S3Mock, Mailpit, Prometheus, Grafana, Jaeger
- **AWS (Terraform):** ECS Fargate, RDS, ElastiCache (Valkey), ALB, CloudFront + S3, SQS, SES, CloudWatch

## How it works

```mermaid
flowchart LR
  B[Browser] --> E["Edge<br/>nginx locally, CloudFront in AWS"]
  E -- "/*" --> F[React app]
  E -- "/api/*" --> A[API]
  E -- "/media/*" --> S3[(S3 photos)]
  A --> PG[(PostgreSQL<br/>source of truth)]
  A --> R[(Redis<br/>catalogue cache, rate limits)]
  A --> S3
  W[Worker] --> PG
  W -- outbox relay --> Q[[SQS + DLQ]]
  Q --> N[Notification consumer] --> M[Email]
  W -. hold and offer expiry, clean-up .-> PG
```

- The API and the worker are the same image started with `APP_RUNTIME_ROLE=API` or `WORKER`.
- A hold is created in one transaction: idempotency record, a per-resource advisory lock, the insert
  (the exclusion constraint rejects overlaps with `409`), an audit row and an outbox event.
- When a booking is cancelled or a hold expires, the first person on the waitlist gets an offer in the
  same transaction.
- Emails go through a transactional outbox, so a committed booking always produces its notification,
  even if the worker crashes mid-way. Duplicates are filtered per event and channel.
- Access tokens are short-lived and kept in memory; the session lives in an HttpOnly refresh cookie that
  rotates on every use, with reuse detection.

## Running locally

Needs Docker Desktop. JDK 25 and Node 24 only if you want to build outside Docker.

```bash
cp .env.example .env
docker compose up --build --wait
```

| URL | |
|---|---|
| http://localhost:3000 | the app |
| http://localhost:8025 | Mailpit (verification and booking emails) |
| http://localhost:3001 | Grafana (login in `.env`) |
| http://localhost:9091 | Prometheus |
| http://localhost:16686 | Jaeger traces |

Register in the app and open the verification email in Mailpit, or sign in as the demo admin from
`.env` (`ADMIN_BOOTSTRAP_EMAIL` / `ADMIN_BOOTSTRAP_PASSWORD`). `docker compose down -v` stops everything
and deletes the local data.

## Tests

```bash
cd backend && ./mvnw verify                      # unit + integration tests (needs Docker)
cd frontend && npm ci && npm run lint && npm run typecheck && npm test
```

With the stack running:

```bash
# end-to-end and accessibility tests in Chromium
docker run --rm --network smart-booking_default --ipc=host -v "$PWD/tests/e2e:/e2e" -w /e2e \
  -e EDGE_HOST=frontend:8080 -e API_URL=http://frontend:8080 -e MAILPIT_URL=http://mailpit:8025 \
  mcr.microsoft.com/playwright:v1.64.0-noble sh -c "npm ci && npx playwright test"

python tests/load/run_load_tests.py              # k6 load tests, checks the database afterwards
python scripts/chaos/worker_crash_recovery.py    # kills the worker mid-batch, checks nothing is lost
python scripts/clean_clone_check.py              # fresh clone + .env.example + full E2E run
```

Registration is rate limited to 10 per hour per address, so running the E2E suite many times in a row
against the same stack will eventually get `429`.

CI runs eight jobs on every push:

| Job | Checks |
|---|---|
| Backend | build, unit and Testcontainers integration tests |
| Frontend | lint, formatting, type check, unit and accessibility tests, production build |
| Database migrations | apply to an empty database, re-run, validate |
| End-to-end | Playwright and axe against the full Compose stack |
| Container images | build and vulnerability scan (Trivy) |
| Secret scan | full git history |
| Terraform | fmt, validate, misconfiguration scan |
| Compose | file validation |

## Deploying to AWS

The Terraform in `infra/terraform` has not been applied; applying it creates billable resources.

You need a Route 53 hosted zone for your domain, SES production access (requested once in the SES
console), and a GitHub environment called `production` for the deploy workflow.

1. `infra/terraform/bootstrap`: `terraform apply` creates the state bucket and its KMS key. Copy
   `envs/production/backend.hcl.example` to `backend.hcl` and fill in the outputs.
2. Copy `envs/production/production.tfvars.example` to `production.tfvars` and fill it in.
3. In `envs/production`: `terraform init -backend-config=backend.hcl`, create the ECR repository first
   (`-target=module.app.aws_ecr_repository.backend`), push a backend image and set `image_tag`.
4. `terraform plan -var-file=production.tfvars -out=tfplan` and `terraform apply tfplan`.
5. Store an RSA private key (3072 bits, PEM) in the secret from `terraform output jwt_secret_arn`.
   The API does not start without it.
6. Force a new deployment of the `api` and `worker` services (Flyway migrates on start), then run the
   `Deploy` workflow, which pushes images, updates ECS and uploads the frontend.

Releases register task definitions outside Terraform, so set `image_tag` to the running tag before any
later `terraform apply`. `terraform destroy` removes everything except the final RDS snapshot and the
state bucket.

## Layout

```
backend/         Spring Boot app (API and worker)
frontend/        React app and the local nginx edge config
infra/           Terraform, local AWS emulator config, Prometheus/Grafana/OTel config
tests/e2e/       Playwright tests
tests/load/      k6 scenarios
scripts/         query-plan, chaos, observability and clean-clone scripts
```

## License

[MIT](LICENSE)
