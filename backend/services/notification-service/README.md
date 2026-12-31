# Notification Service

Notification Service owns personal in-app notifications. The block implements the domain, DynamoDB persistence, scoped REST API and JWT resource-server security. Kafka, RabbitMQ, Mailpit, n8n and frontend integration are deliberately deferred.

## Local run

Start disposable DynamoDB Local on `127.0.0.1:8000`, provide an Identity public RSA key outside the repository, and run:

```powershell
$env:NOTIFICATION_JWT_PUBLIC_KEY_PATH = 'C:\path\outside\repo\jwt-public.pem'
mvn -B -ntp -f backend/pom.xml -pl services/notification-service -am verify
mvn -B -ntp -f backend/pom.xml -pl services/notification-service -am spring-boot:run -Dspring-boot.run.profiles=local
```

The local profile creates the `notifications` table in DynamoDB Local. API documentation is available at `/swagger-ui/index.html` only with the `local` profile. Compose exposes Notification on host port `8086` because Consultation's gRPC-Web sidecar already uses host port `8085`; the container remains on port `8085`.

## DynamoDB model

The table has primary keys `pk` and `sk`, plus `UnreadIndex` and `HistoryIndex`:

| Key | Value | Purpose |
|---|---|---|
| `pk` | `USER#<recipientId>` | Recipient ownership boundary |
| `sk` | `NOTIFICATION#<deterministicId>` | Idempotent item identity and direct read |
| `historyPk/historySk` | recipient / `createdAt#id` | Reverse chronological pagination |
| `unreadPk/unreadSk` | recipient / `createdAt#id` only while unread | Efficient unread count |

The deterministic ID is derived from `idempotencyKey`, recipient and channel. Conditional writes make retries return the original item without duplicates. No TTL is configured.

Appointment messaging is disabled by default and consumes only the existing `appointment.events.v1` Kafka envelope and `notification.appointment-reminders.v1` RabbitMQ queue. It stores two durable slots (`24H`, `1H`) in the same DynamoDB table, with doctor `IN_APP` recipient state and patient `EMAIL` reference state (`patientId` only). Version/event conditional writes make Kafka/Rabbit duplicates harmless; newer versions replace state and `CANCEL` removes the due-index key. `ReminderDueIndex` is the bounded future lookup index. n8n timing remains an external workflow responsibility.

## SMTP configuration

Mail delivery remains disabled unless `NOTIFICATION_MAIL_ENABLED=true`. Mailpit works with the defaults (`localhost:1025`, no authentication and no TLS). For Gmail or another SMTP provider, set `NOTIFICATION_SMTP_HOST`, `NOTIFICATION_SMTP_PORT`, `NOTIFICATION_SMTP_USERNAME`, `NOTIFICATION_SMTP_PASSWORD`, `NOTIFICATION_SMTP_AUTH=true`, and `NOTIFICATION_SMTP_STARTTLS=true`; authentication without credentials or STARTTLS fails closed. Connection and read/write timeouts are bounded by `NOTIFICATION_SMTP_CONNECT_TIMEOUT` and `NOTIFICATION_SMTP_READ_TIMEOUT`.

For a controlled QA smoke test, set `NOTIFICATION_MAIL_ALLOWED_RECIPIENT` to the single synthetic test address. When set, other recipients are marked non-deliverable and are not sent. Keep the Gmail password outside the repository and inject it through the approved secret mechanism. No historical delivery should be enabled for a real mailbox without an explicit test recipient and a reviewed delivery state.

## API

| Method | Path | Scope |
|---|---|---|
| GET | `/api/v1/notifications` | Authenticated caller's history |
| GET | `/api/v1/notifications/unread-count` | Authenticated caller |
| GET | `/api/v1/notifications/{id}` | Authenticated caller's own item |
| PATCH | `/api/v1/notifications/{id}/read` | Authenticated caller's own item |
| PATCH | `/api/v1/notifications/read-all` | Authenticated caller's own items |
| POST | `/internal/v1/notifications/events` | Authenticated service token with `NOTIFICATION_EVENT_WRITE` |

All user ownership comes from JWT `sub`; a caller cannot select another recipient. Admin delivery operations are explicitly deferred to KAN-74 and are not part of this block. Internal delivery uses the short-lived Identity service token with `token_use=service`, the dedicated audience and `NOTIFICATION_EVENT_WRITE`; human access tokens are rejected on the internal route and service tokens are rejected on personal routes. The client id/secret and stable principal UUID are external configuration, blank by default, and the Identity private key never leaves Identity. The token endpoint must remain on the private service network; no new OAuth server, refresh flow or human permission is introduced. n8n is the intended internal caller boundary for the later workflow block.
