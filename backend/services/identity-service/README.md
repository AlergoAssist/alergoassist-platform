# AlergoAssist Identity Service

Identity Service issues access tokens, manages accounts and sessions, and publishes the role and permission catalog. The Java domain has no dependency on Spring or JPA.

## Architecture and persistence

| Input port | Application responsibility |
| --- | --- |
| `AuthenticationUseCase` | Sign-in, refresh, logout and the current profile |
| `UserManagementUseCase` | Users, role assignments, passwords and initial administrator bootstrap |
| `AuthorizationQueryUseCase` | Read-only role and permission catalog |

The REST controllers call these ports. The services use dedicated persistence ports for users, sessions, authorization and audit. The session lifecycle component shares the live-session checks and revocation rules.

Spring Data JPA repositories load accounts, session records and the authorization catalog. The adapters use managed entities for account changes and session creation, with explicit mapping to the domain. Role memberships are fetched in one batched query per user page. Catalog queries fetch role permissions with the role, and user profile and page reads use a consistent snapshot across queries.

JDBC takes PostgreSQL row locks and applies set-based role assignment changes so retained roles keep their original assignment timestamps. The administration row is locked before any user row involved in an administrative change. Refresh first locates the session and owner using the current or consumed hash, then takes the user lock before loading the session through JPA. This ordering avoids caching a pre-rotation session. JDBC also records consumed hashes, updates the refresh hash, revokes sessions with `UPDATE ... RETURNING`, and writes audit rows using PostgreSQL's `inet` type and an optional actor lookup. JPA and JDBC share the application service transaction. New users are flushed before JDBC writes rows that reference them.

Flyway owns the schema and Hibernate starts with `ddl-auto: validate`. The existing V1 and V2 migrations create and seed the schema. V3 adds `consumed_refresh_tokens`, binds sessions to their transport and correlates audit events. The main tables are `users`, `roles`, `permissions`, `user_roles`, `role_permissions`, `sessions` and `audit_events`.

## Local setup

Use Java 21, Maven, Docker, and OpenSSL. Run these commands from the repository root. The existing root `.env` supplies `IDENTITY_DB_PORT`, `IDENTITY_DB_NAME`, `IDENTITY_DB_USER`, and `IDENTITY_DB_PASSWORD` to Compose and the local Spring profile.

```powershell
docker compose up -d identity-db
docker compose ps identity-db
mvn -B -ntp -f backend/pom.xml clean verify
```

Tests use PostgreSQL 16.16 in Testcontainers, generated RSA keys, and synthetic credentials. The running Compose database is independent of the test database. JUnit and Mockito cover the application services and audit sampling. PostgreSQL integration tests check batched JPA loading, rollback across JPA and JDBC, and concurrency at the API boundary. The API suite exercises local and directory account operations.

### Signing keys

Create a directory owned and readable only by the service account, outside the repository. Use the absolute paths of the files when configuring the service. The private file must be PKCS#8 PEM and the public file must be X.509 PEM.

```powershell
$identitySecrets = Join-Path $env:LOCALAPPDATA 'AlergoAssist\identity'
New-Item -ItemType Directory -Force -Path $identitySecrets | Out-Null
$env:IDENTITY_JWT_PRIVATE_KEY_PATH = Join-Path $identitySecrets 'jwt-private.pem'
$env:IDENTITY_JWT_PUBLIC_KEY_PATH = Join-Path $identitySecrets 'jwt-public.pem'

# Run these two commands once for a new pair. Preserve existing signing keys.
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out $env:IDENTITY_JWT_PRIVATE_KEY_PATH
openssl pkey -in $env:IDENTITY_JWT_PRIVATE_KEY_PATH -pubout -out $env:IDENTITY_JWT_PUBLIC_KEY_PATH
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:IDENTITY_ALLOW_INSECURE_LOCAL_HTTP = 'true'
```

On Windows, use NTFS permissions to restrict access to the private key and the bootstrap password file. Keep both outside source control. The local profile binds to `127.0.0.1`. Its explicit HTTP setting is intended for local development only. Other profiles require HTTPS on Identity APIs and authenticated monitoring endpoints. Configure the server's TLS certificate and key externally through Spring Boot SSL settings. If a proxy terminates client TLS, it must also use TLS to reach the service. The service ignores client-supplied forwarding headers.

### Initial administrator

On a fresh database only, place a generated password of 15 to 128 characters in a protected UTF-8 file. A trailing line ending is allowed. Use the local Spring profile and the signing key environment from above.

```powershell
$env:IDENTITY_BOOTSTRAP_ENABLED = 'true'
$env:IDENTITY_BOOTSTRAP_FIRST_NAME = 'Initial'
$env:IDENTITY_BOOTSTRAP_LAST_NAME = 'Administrator'
$env:IDENTITY_BOOTSTRAP_USERNAME = 'initial-admin'
$env:IDENTITY_BOOTSTRAP_EMAIL = 'initial-admin@example.test'
$env:IDENTITY_BOOTSTRAP_PASSWORD_FILE = Join-Path $identitySecrets 'initial-admin-password.txt'

java -jar backend/services/identity-service/target/identity-service-0.1.0-SNAPSHOT.jar
```

Bootstrap acquires the administration lock and creates an active local `ADMIN` only when the user table is empty. Later starts with bootstrap enabled leave the existing account and its password in place. After the first successful start, stop the process, unset the bootstrap settings, and restart. Use the configured secret storage for the administrator credential and remove the temporary bootstrap file when it is no longer needed.

```powershell
Remove-Item Env:IDENTITY_BOOTSTRAP_ENABLED
Remove-Item Env:IDENTITY_BOOTSTRAP_PASSWORD_FILE
java -jar backend/services/identity-service/target/identity-service-0.1.0-SNAPSHOT.jar
```

From a second terminal, check health and OpenAPI.

```powershell
Invoke-RestMethod 'http://127.0.0.1:8081/actuator/health'
$identitySpec = Invoke-RestMethod 'http://127.0.0.1:8081/v3/api-docs'
$identitySpec.info
```

Swagger UI is available at `http://127.0.0.1:8081/swagger-ui.html` in the local profile. Obtain an access token using the browser or native flow below and use **Authorize** to supply the bearer token when testing protected operations.

### Configuration

| Environment variable | Purpose | Default |
| --- | --- | --- |
| `IDENTITY_JWT_PRIVATE_KEY_PATH`, `IDENTITY_JWT_PUBLIC_KEY_PATH` | Matching RSA signing and verification keys, at least 2048 bits | Required |
| `IDENTITY_JWT_ISSUER`, `IDENTITY_JWT_AUDIENCE` | Expected issuer and audience for downstream validation | `urn:alergoassist:identity`, `alergoassist-api` |
| `IDENTITY_ALLOWED_ORIGINS` | Comma-separated explicit web origins, including scheme and port | Empty. Same-origin requests work without CORS. |
| `IDENTITY_RATE_LIMIT_REQUESTS` | Authentication requests allowed per IP per window | `30` |
| `IDENTITY_RATE_LIMIT_CLIENTS` | Maximum number of in-memory IP buckets per process | `2048` |
| `IDENTITY_RATE_LIMIT_WINDOW` | Fixed window, for example `1m` | `1m` |
| `IDENTITY_ALLOW_INSECURE_LOCAL_HTTP` | Allow loopback HTTP and development cookies when `local` is the sole active profile | `false` |
| `IDENTITY_SWAGGER_ENABLED` | Enable OpenAPI and Swagger UI under the sole `local` profile | `true` locally |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Standard datasource configuration outside `local` | Required outside `local` |

The limiter uses the connection IP, covers login, refresh and both logout operations, and returns `429` with `Retry-After` when a bucket is exhausted. It refuses new buckets when capacity is full until an existing window expires. In a proxied deployment the local bucket may be shared by the proxy's clients. Distributed rate limiting and per-client edge throttling are deferred to infrastructure integration.

## API

The base path for public operations is `/api/v1`. Protected operations use `Authorization: Bearer <access token>`. IDs are UUIDs and timestamps are UTC. User and doctor lists are zero-based, default to 20 entries and accept `page` (0 to 10000) and `size` (1 to 100). The user list accepts `status`, `role`, and a case-insensitive literal `search`.

| Method and path | Access | Success |
| --- | --- | --- |
| `POST /api/v1/auth/login` | Username and password | 200 |
| `POST /api/v1/auth/refresh` | Current refresh credential | 200 |
| `POST /api/v1/auth/logout` | Authenticated user | 204 |
| `POST /api/v1/auth/logout-all` | Authenticated user with a live session | 204 |
| `GET /api/v1/auth/me` | Authenticated user | 200 |
| `POST /api/v1/users` | `USER_CREATE` and role assignment authority | 201 with `Location` |
| `POST /api/v1/users/active-directory` | Active administrator with `USER_CREATE` and `ROLE_ASSIGN` | 201 with `Location` |
| `GET /api/v1/users` | `USER_READ` | 200 |
| `GET /api/v1/users/{id}` | `USER_READ` | 200 |
| `PUT /api/v1/users/{id}` | `USER_UPDATE` | 200 |
| `PATCH /api/v1/users/{id}/status` | `USER_STATUS_UPDATE` | 200 |
| `PUT /api/v1/users/{id}/roles` | `ROLE_ASSIGN` | 200 |
| `PUT /api/v1/users/me/password` | Authenticated local user with a live session | 204 |
| `GET /api/v1/users/doctors` | `DOCTOR_LIST` | 200 |
| `GET /api/v1/roles` | `ROLE_READ` | 200 |
| `GET /api/v1/roles/{id}` | `ROLE_READ` | 200 |
| `GET /api/v1/permissions` | `PERMISSION_READ` | 200 |
| `GET /internal/v1/users/{id}/verification` | Valid JWT with both `DOCTOR_VERIFY` and `PATIENT_ASSIGN` | 200 |

For verification, check for status `ACTIVE` and the `DOCTOR` role in the response. A known user without that role has an empty role list. Infrastructure integration must isolate this route on the internal network and omit it from the future public API Gateway. Patient and clinical data authorization belongs to the services that own those records.

Errors use RFC 9457 `application/problem+json`. Statuses include 400 for invalid inputs, 401 for failed authentication, 403 for denied access, 404 for missing resources, 409 for conflicts, and 429 for rate limits. The service includes `X-Correlation-ID` in responses and `correlationId` in problem documents. Clients can supply a UUID correlation ID to trace a request across services.

### Browser clients

1. Make a credentialed `GET /api/v1/auth/me` request and read the `X-CSRF-Token` response header. The handshake returns the token header and cookie even when authentication is absent and the response is 401.
2. Send the masked header value as `X-CSRF-Token` on credentialed login, refresh and logout requests. Send login as JSON with `username` and `password`. For refresh, send an empty JSON object. The bearer token is required for logout and logout-all.
3. Keep the access token in memory. Let the browser manage the HttpOnly, Secure, SameSite=Strict refresh and CSRF cookies. Deploy the UI and API on the same site. For different origins on that site, configure the explicit UI origin and use `credentials: "include"`.
4. Serialize refresh requests for a session, including across browser tabs. A duplicate refresh can revoke the session and require signing in again.

### Native clients

Send `X-Identity-Client: native` on login, refresh, and logout operations. The service rejects native mode when the request carries cookies, browser origin or referrer information, or Fetch Metadata headers, and the browser CORS policy excludes the native header. Send JSON with `username` and `password` for login and `refreshToken` for refresh. Save the returned refresh token in OS-protected credential storage and replace it on every rotation. Use TLS and send access tokens only in the bearer header. Refresh credentials are bound to the transport selected at login.

### Account, token, and session rules

Local passwords use Argon2id. The service normalizes usernames and email addresses, requires a role for active users, and uses database uniqueness for both identifiers. Administrative mutations check the caller's session and current permissions. Creating an active account includes explicit role assignment. Administrators can assign roles to other accounts and may remove their own roles when the active-account and last-administrator rules allow it. They cannot add roles to their own account through the role endpoint.

Access tokens are signed with RS256 and carry `sub`, `roles`, `permissions`, `sid`, `jti`, `iat`, `exp`, `iss`, `aud` and `token_use`. The maximum lifetime is 15 minutes and expiration is capped at the session deadline. Downstream services should verify the signature and applicable claims with the configured public key and their intended audience.

An absolute eight-hour session starts at login. Refresh tokens contain 256 bits of random entropy. PostgreSQL stores only their SHA-256 hashes, including consumed hashes for reuse detection. Rotation and revocation are serialized on the user row. A successful rotation changes the refresh token immediately. Detecting reuse of a consumed token revokes that session. Logout, account deactivation, a password change and a role change revoke the applicable sessions. **Access tokens already issued can remain valid until they expire after session revocation.** Operations that explicitly require a live session check the session database before making changes.

The internal service-token endpoint `/internal/v1/auth/service-token` is disabled when `IDENTITY_SERVICE_CLIENT_ID`, `IDENTITY_SERVICE_CLIENT_SECRET` or `IDENTITY_SERVICE_PRINCIPAL_ID` is absent. When configured outside the repository, it compares client headers in constant time and issues only a five-minute RS256 token with `token_use=service`, the configured internal audience, a stable technical `sub`/`sid`, no human roles and the fixed `NOTIFICATION_EVENT_WRITE` permission. It is an internal-network boundary for n8n's later integration, not a general OAuth client system; the private signing key remains in Identity.

Flyway V3 binds sessions to a transport and revokes preexisting sessions that lack that binding. It creates the consumed-token table, adds audit correlation IDs, deactivates roleless legacy accounts, and removes the four `PATIENT_*` grants inherited by `ADMIN` from V2. A staff member with administrative duties can receive additional workflow roles through an explicit assignment by another authorized administrator.

Flyway V4 grants `PATIENT_APPOINTMENT_CONTEXT` and `APPOINTMENT_DOCTOR_VERIFY` to `ADMIN`, `ASSISTANT` and `DOCTOR`. These grants are independent of the patient-assignment permissions. Obtain a fresh access token to use the new authorities.

`GET /internal/v1/appointments/doctors/{id}/verification` uses the caller's Identity access token and accepts an optional `X-Correlation-ID`. It requires `APPOINTMENT_DOCTOR_VERIFY`. Administrators and assistants can verify any doctor. A caller acting only as a doctor can verify their own ID. An eligible result is HTTP 200 with only `id`, `status` (`ACTIVE`) and `roles` (`["DOCTOR"]`). Missing, inactive and non-doctor users return 404. Missing or invalid credentials return 401 and insufficient scope returns 403. The existing patient-assignment verification route retains its own permission and response rules.

| Role | Seeded permission scope after V3 |
| --- | --- |
| `ADMIN` | Account and role administration, catalog access, `DOCTOR_LIST` and `DOCTOR_VERIFY` |
| `DOCTOR` | `PATIENT_READ` |
| `ASSISTANT` | `DOCTOR_LIST`, `DOCTOR_VERIFY`, and all four `PATIENT_*` permissions |
| `NURSE` | `PATIENT_READ` |

### Observability and follow-up

Logs use SLF4J and structured Logback output. Account lifecycle, role changes, session events and sampled access denials are persisted in `audit_events`. Each process persists at most one rate-limit rejection and up to 64 samples of each other repeated rejection reason per one-minute window. A sample carries its request correlation ID. Micrometer counters `identity.security.rejections` and `identity.security.audit.suppressed` track all rejections eligible for sampling and the suppressed subset, tagged by the fixed reason. Audit events for detected refresh reuse and the resulting revocation are persisted together even when the request returns 401. Credential-bearing records redact secrets from their string representations.

Health is public with details hidden. `/actuator/info` and `/actuator/prometheus` require an `ADMIN` bearer token over HTTPS outside explicitly enabled local HTTP. Keep their routes restricted to operational access. The default runtime serves no Swagger or OpenAPI endpoints.

Expired session, consumed refresh hash, and audit-event retention currently require an operational policy. Signing-key replacement is configured externally and the decoder accepts one public key at a time.

## Active Directory

The login use case loads the registered application account and requires its local status to be active. For `LOCAL`, authentication uses Argon2id. For `ACTIVE_DIRECTORY`, the `DirectoryAuthentication` port uses the infrastructure LDAPS adapter. An unknown username is rejected without searching the directory or creating an account.

The adapter connects to the configured controller, verifies its TLS certificate and hostname, and binds as the read-only service account. It searches the configured OU subtree for the linked binary `objectGUID` and checks the returned GUID and account status. The user credential is then validated with an [AD DS simple bind using the GUID in braces](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-adts/6a5891b8-928e-4b75-a4a5-0e3b77eaca52). Directory renames within the configured subtree preserve the link. LDAP searches use typed equality filters and referral following is disabled.

PostgreSQL supplies application roles and permissions. AD groups have no effect on JWT grants. The service uses its existing session, token and audit mechanisms and preserves at least one active local administrator. There is no password hash for a linked account. The existing unique `users.external_id` column stores the canonical GUID string, so this feature requires no schema migration.

### Directory configuration

| Environment variable | Purpose | Default |
| --- | --- | --- |
| `IDENTITY_AD_ENABLED` | Enable directory login, refresh checks and provisioning | `false` |
| `IDENTITY_AD_URL` | Controller endpoint in `ldaps://hostname[:port]` form with a DNS hostname | Required when enabled. Omitted port means 636. |
| `IDENTITY_AD_BASE_DN` | Domain base DN | Required when enabled |
| `IDENTITY_AD_USER_SEARCH_BASE` | Absolute search DN at or below the base DN | Required when enabled |
| `IDENTITY_AD_SERVICE_PRINCIPAL` | Read-only directory service bind principal (UPN) | Required when enabled |
| `IDENTITY_AD_SERVICE_PASSWORD_FILE`, `IDENTITY_AD_SERVICE_PASSWORD` | Service bind password | Exactly one source when enabled |
| `IDENTITY_AD_TRUST_STORE_PATH` | Absolute path to the dedicated Java TrustStore | Required when enabled |
| `IDENTITY_AD_TRUST_STORE_PASSWORD_FILE`, `IDENTITY_AD_TRUST_STORE_PASSWORD` | Dedicated TrustStore password | Exactly one source when enabled |
| `IDENTITY_AD_TRUST_STORE_TYPE` | Java KeyStore type | `PKCS12` |
| `IDENTITY_AD_CONNECT_TIMEOUT_MS` | Connection timeout in milliseconds (1 to 30000) | `2000` |
| `IDENTITY_AD_READ_TIMEOUT_MS` | LDAP bind and search response timeout in milliseconds (1 to 30000) | `3000` |

Keep the dedicated TrustStore and password files outside the repository and restrict their NTFS permissions to the service operator. Use protected UTF-8 password files with an optional final LF or CRLF. Grant the bind account read access to the configured subtree and the user identity and account-status attributes. The TrustStore must contain the verified controller certificate or its issuing CA. A per-adapter TLS context uses this store and verifies the hostname from the LDAPS URL. Keep the controller's certificate hostname in that URL even when the network connection is forwarded through loopback. Restart the service after changing secret files or the TrustStore.

### Manual validation setup

Run this procedure from the repository root after review. Use the existing SSH configuration for the EC2 bastion. In a separate PowerShell window, start the forward, replacing `aa-bastion` with its configured SSH alias.

```powershell
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:1636:172.31.31.254:636 aa-bastion
```

Use a disposable local database for manual validation. The following example starts a separate PostgreSQL container with an in-memory data directory and a loopback-only port. The database password shown is fictitious and scoped to this disposable database.

```powershell
mvn -B -ntp -f backend/pom.xml clean verify
$identityJar = (Resolve-Path 'backend/services/identity-service/target/identity-service-0.1.0-SNAPSHOT.jar').Path
docker run --rm -d --name alergoassist-ad-validation-db -p 127.0.0.1:15433:5432 --tmpfs /var/lib/postgresql/data -e POSTGRES_DB=identity_ad_validation -e POSTGRES_USER=identity_validation -e POSTGRES_PASSWORD=disposable-validation-db postgres:16.16
docker exec alergoassist-ad-validation-db pg_isready -U identity_validation -d identity_ad_validation

$identitySecrets = Join-Path $env:LOCALAPPDATA 'AlergoAssist\identity'
$directorySecrets = Join-Path $env:LOCALAPPDATA 'AlergoAssist\active-directory'
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:IDENTITY_ALLOW_INSECURE_LOCAL_HTTP = 'true'
$env:IDENTITY_DB_PORT = '15433'
$env:IDENTITY_DB_NAME = 'identity_ad_validation'
$env:IDENTITY_DB_USER = 'identity_validation'
$env:IDENTITY_DB_PASSWORD = 'disposable-validation-db'
$env:IDENTITY_JWT_PRIVATE_KEY_PATH = Join-Path $identitySecrets 'jwt-private.pem'
$env:IDENTITY_JWT_PUBLIC_KEY_PATH = Join-Path $identitySecrets 'jwt-public.pem'
$env:IDENTITY_BOOTSTRAP_ENABLED = 'true'
$env:IDENTITY_BOOTSTRAP_FIRST_NAME = 'Validation'
$env:IDENTITY_BOOTSTRAP_LAST_NAME = 'Administrator'
$env:IDENTITY_BOOTSTRAP_USERNAME = 'validation-admin'
$env:IDENTITY_BOOTSTRAP_EMAIL = 'validation-admin@example.test'
$env:IDENTITY_BOOTSTRAP_PASSWORD_FILE = Join-Path $identitySecrets 'validation-admin-password.txt'

$env:IDENTITY_AD_ENABLED = 'true'
$env:IDENTITY_AD_URL = 'ldaps://alergo-dc01.ad.alergoassist.test:1636'
$env:IDENTITY_AD_BASE_DN = 'DC=ad,DC=alergoassist,DC=test'
$env:IDENTITY_AD_USER_SEARCH_BASE = 'OU=Users,OU=AlergoAssist,DC=ad,DC=alergoassist,DC=test'
$env:IDENTITY_AD_SERVICE_PRINCIPAL = 'svc.identity@ad.alergoassist.test'
$env:IDENTITY_AD_SERVICE_PASSWORD_FILE = Join-Path $directorySecrets 'service-password.txt'
$env:IDENTITY_AD_TRUST_STORE_PATH = Join-Path $directorySecrets 'alergoassist-ad-truststore.p12'
$env:IDENTITY_AD_TRUST_STORE_PASSWORD_FILE = Join-Path $directorySecrets 'truststore-password.txt'
$env:IDENTITY_AD_TRUST_STORE_TYPE = 'PKCS12'
$env:IDENTITY_AD_CONNECT_TIMEOUT_MS = '2000'
$env:IDENTITY_AD_READ_TIMEOUT_MS = '3000'

Push-Location $env:TEMP
try { java -jar $identityJar } finally { Pop-Location }
```

Use the existing signing keys or follow the signing key setup above. Place a generated validation administrator password in the configured file and set the two directory password file paths to protected files supplied through your secret-management process. If using files, leave the corresponding direct password variables unset. The dedicated TrustStore's verified controller certificate uses alias `alergoassist-ad`. Run the jar from the temporary directory so the service takes the isolated connection settings from the process environment. Start it after `pg_isready` reports that the database is accepting connections. Check `GET http://127.0.0.1:8081/actuator/health`. Stop the jar and tunnel when finished, then run `docker stop alergoassist-ad-validation-db` to remove the disposable database.

### Provision and sign in with Postman

Use `http://127.0.0.1:8081` with the local settings above. Send JSON with `Content-Type: application/json`. Disable Postman's cookie jar for native-mode requests and use local secret variables for real credentials and tokens. The passwords below are fictitious.

1. Send `POST /api/v1/auth/login` with `X-Identity-Client: native`. Save the response's `accessToken` as `adminAccessToken` for the next request.

   ```json
   {"username":"validation-admin","password":"fictitious-local-admin-password"}
   ```

2. Send `POST /api/v1/users/active-directory` with `Authorization: Bearer {{adminAccessToken}}`. An authorized administrator supplies an application username and explicit PostgreSQL roles. `directoryAccount` accepts the AD `sAMAccountName` or UPN. The service resolves and associates the GUID, and returns `201 Created` with the new user's `Location`.

   ```json
   {
     "firstName": "Sample",
     "lastName": "Doctor",
     "email": "sample.doctor@example.test",
     "username": "clinic-doctor",
     "directoryAccount": "ad.doctor@ad.alergoassist.test",
     "roles": ["DOCTOR"]
   }
   ```

3. Send `POST /api/v1/auth/login` with `X-Identity-Client: native`. Use the application username and the linked AD user's password. Check that the response includes an access and refresh token and that the access token grants the application role and its database permissions.

   ```json
   {"username":"clinic-doctor","password":"fictitious-directory-password"}
   ```

4. Send `POST /api/v1/auth/refresh` with `X-Identity-Client: native` and the current refresh token. Replace the saved refresh token after rotation.

   ```json
   {"refreshToken":"{{directoryRefreshToken}}"}
   ```

5. Repeat login with a wrong password and with an unprovisioned username and expect `401`. Try provisioning the same AD identity with a different application username and expect `409`. Stop the tunnel and check that directory login and refresh return `401` while the local administrator can still sign in. Restore the tunnel and retry the same refresh token before it expires. In a directory environment approved for account-state changes, disable or expire a disposable AD account and verify that login fails and an attempted refresh revokes its session. Use the application status endpoint to validate local deactivation and session revocation independently.

### Errors, refresh policy, and operational limits

Login and refresh return the same generic `401` for failed credentials, inactive or missing accounts, linkage mismatches, disabled integration, and directory connection, timeout or TLS failures. Provisioning returns `400` when a name does not resolve to one eligible user, `409` for an existing link or profile conflict, and `503` when the integration is disabled or a directory operation fails.

Each directory refresh re-reads the linked GUID, the account-disabled flag and the account expiry from AD using the service account. If the account is disabled, expired, missing or moved outside the search subtree, the attempted application session is revoked. An outage, TLS failure or disabled integration denies rotation without consuming a valid refresh token. Password changes, password expiry and lockout in AD are evaluated at the next password bind. Account status is checked on login and refresh, so previously issued access tokens may remain valid until their expiry of up to 15 minutes. Application deactivation revokes all application sessions immediately.

The adapter targets a single AD DS controller. A deleted and recreated directory account has a new GUID and requires explicit provisioning under a distinct application identity. In-place provider conversion and reassignment of an existing link are unavailable. Directory requests run while their application operation holds its existing database locks, so use bounded timeouts and monitor the directory's availability and connection latency.

Micrometer records count and latency through the `identity.directory.operation` timer. Tags are `operation` (`login`, `provision`, `refresh`) and `outcome` (`success`, `rejected`, `unavailable`, `timeout`, `tls_error`). Structured logs use the same fixed fields. The existing rejection audit records generic login and refresh failures and applies its usual sampling policy. Use the timer's outcome counts to monitor availability. Automated tests use generated TLS certificates, loopback LDAP or mocks, and isolated PostgreSQL via Testcontainers. Manual end-to-end validation against the AD DS controller is pending.
