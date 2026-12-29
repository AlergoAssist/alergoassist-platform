# RDS PostgreSQL bootstrap

The bootstrap is an operator action from the approved Shared Bastion path. It does not create AWS resources and does not write credentials to Terraform state. Run it only after the private route, RDS security group and verified RDS CA path have been validated.

The script reads the RDS administrator JSON from Secrets Manager and reads each service `db_password` from its runtime secret. Secret values remain in process memory or PostgreSQL standard input; they are never command arguments, Terraform variables, repository files or normal command output. The temporary `PGPASSFILE` is deleted in a `finally` block.

Create a local service map outside version control. It contains identifiers and secret ARNs, not secret values:

```json
[
  {
    "service": "identity",
    "database": "identity_db",
    "role": "identity_app",
    "secret_arn": "arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:alergoassist/qa/identity/runtime"
  },
  {
    "service": "patient",
    "database": "patient_db",
    "role": "patient_app",
    "secret_arn": "arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:alergoassist/qa/patient/runtime"
  },
  {
    "service": "appointment",
    "database": "appointment_db",
    "role": "appointment_app",
    "secret_arn": "arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:alergoassist/qa/appointment/runtime"
  },
  {
    "service": "consultation",
    "database": "consultation_db",
    "role": "consultation_app",
    "secret_arn": "arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:alergoassist/qa/consultation/runtime"
  }
]
```

From the Bastion, with `psql`, AWS CLI and the approved RDS CA file installed:

```powershell
pwsh -File .\scripts\infrastructure\bootstrap-rds-postgres.ps1 `
  -Environment qa `
  -RdsEndpoint <private-rds-endpoint> `
  -AdminSecretArn <rds-admin-secret-arn> `
  -ServiceSecretMapPath <path-to-local-service-map.json> `
  -CaCertificatePath <path-to-rds-ca.pem>
```

The operation is idempotent: roles are created only when absent, passwords are synchronized from the service secrets, databases are created only when absent, and ownership, `CONNECT`, schema privileges and role memberships are reconciled on every run. Application roles are `LOGIN`, `NOSUPERUSER`, `NOCREATEDB`, `NOCREATEROLE`, `NOREPLICATION` and `NOINHERIT`. Public database/schema access and cross-service role memberships are revoked. Flyway continues to run as the service role over `sslmode=verify-full`.

The bootstrap creates a five-field `PGPASSFILE` entry (`host:port:database:username:password`) using the administrator username read from the RDS administrator secret. The temporary file is restricted to the current operator and deleted in `finally`, including failure paths. Set `PGHOSTADDR=127.0.0.1` only when using a local SSH tunnel; keep `-RdsEndpoint` as the real RDS hostname so `sslmode=verify-full` validates the certificate SAN.

The script accepts Consultation for QA preparation and applies the same isolated, idempotent role and database contract. It rejects Consultation outside QA. This bootstrap does not authorize publication or deployment; the CI catalog and QA workflow keep `deployable=false` gated separately.

## Confirmed QA result — Phase 5.6.6

The operator executed the bootstrap against QA RDS twice through the approved Bastion and TLS tunnel. Both executions completed successfully, including the AWS RDS-compatible role reconciliation that avoids changing restricted `SUPERUSER` and `REPLICATION` attributes on application roles.

- The shared physical PostgreSQL instance contains `identity_db`, `patient_db`, `appointment_db` and `consultation_db`.
- Each database has its exclusive service owner; service roles remain non-superuser, cannot create databases or roles, cannot replicate and use `NOINHERIT`.
- `alergo_admin` retains the required administrative memberships with `ADMIN=true`, `SET=true` and `INHERIT=false`. Unauthorized cross-service memberships are absent.
- Four service-owned TLS connections succeeded and twelve cross-service connection attempts were rejected by PostgreSQL permissions. The validation after the second bootstrap passed 16/16 checks with exit code 0.

The instance is physically shared and Single-AZ for QA. Logical database, ownership, role and privilege isolation is validated; performance and capacity under representative application load remain pending.

The runtime secret contract contains no generated values in this repository. Each service requires `db_password`, `jwt_public_pem`, `rds_ca_pem`, `server_keystore_b64` and `server_keystore_password`. Identity additionally requires `jwt_private_pem`; its Active Directory fields (`ad_truststore_b64`, `ad_truststore_password`, `ad_bind_principal`, `ad_bind_password`) are required only when AD integration is enabled. Appointment requires `identity_tls_truststore_b64` and `identity_tls_truststore_password`; Patient uses `identity_tls_truststore_b64` only when its private CA option is enabled. Consultation requires `appointment_tls_truststore_b64`, `grpc_certificate_pem` and `grpc_private_key_pem`. Its Envoy secret separately requires `consultation_grpc_ca_pem`.

Before running the PostgreSQL bootstrap, initialize only missing `db_password` fields with the reusable operator script. It validates the QA account, reads the non-secret `handoff` output, preserves existing JSON fields and passwords, stops when versions exist without `AWSCURRENT`, and never prints secret values:

```powershell
pwsh -File .\scripts\infrastructure\initialize-rds-runtime-secrets.ps1 `
  -TerraformDirectory .\infrastructure\terraform\environments\qa `
  -AwsProfile alergoassist-qa `
  -ExpectedAccountId 072800617177 `
  -ServiceMapPath (Join-Path $env:TEMP 'alergoassist-qa-rds-service-map.json')
```

### Runtime TLS and JWT material

The repository does not contain a certificate or keystore generator. Identity's README documents the OpenSSL command for a new RSA JWT pair; preserve an existing pair and never regenerate it during a runtime activation. The reusable `initialize-runtime-secrets.ps1` script accepts operator-provided material under a local directory with `shared`, `identity`, `patient` and `appointment` subdirectories. It reads the Terraform handoff, validates the QA account, fills only absent fields, preserves `db_password` and valid existing fields, writes through a protected temporary JSON file, and removes that file in `finally`.

Required fields are `db_password`, `jwt_public_pem`, `rds_ca_pem`, `server_keystore_b64` and `server_keystore_password` for all three services; Identity additionally requires `jwt_private_pem` and, because QA AD is enabled, `ad_truststore_b64`, `ad_truststore_password`, `ad_bind_principal` and `ad_bind_password`; Appointment additionally requires `identity_tls_truststore_b64` and `identity_tls_truststore_password`. The script never generates AD credentials, private CA material or server certificates. Missing operator material stops before any write.

Prepare the local material directory outside source control, then run:

```powershell
$tfRoot = (Resolve-Path '.\infrastructure\terraform\environments\qa').Path
$material = Join-Path $env:TEMP 'alergoassist-qa-runtime-material'
$serviceMap = Join-Path $env:TEMP 'alergoassist-qa-runtime-secret-map.json'

pwsh -File .\scripts\infrastructure\initialize-runtime-secrets.ps1 `
  -TerraformDirectory $tfRoot `
  -AwsProfile alergoassist-qa `
  -ExpectedAccountId 072800617177 `
  -MaterialDirectory $material `
  -AwsRegion us-east-1

Remove-Item -LiteralPath $serviceMap -Force -ErrorAction SilentlyContinue
```

The material file names are the exact JSON field names. Shared files may be placed under `shared` for `jwt_public_pem` and `rds_ca_pem`; service-specific files take precedence only when a shared file is absent. Do not place passwords, PEMs, base64 keystores or truststores in the repository or pass them as command arguments.

The script must be reviewed and executed by the operator from the approved environment; it is not part of Terraform and must not be run from CI.

## PostgreSQL validation

Run `Inspect` first. It uses the non-secret Terraform `handoff`, reads the administrator secret through the approved AWS profile, connects with `verify-full` and reports roles, database owners and memberships without modifying PostgreSQL:

```powershell
pwsh -File .\scripts\infrastructure\validate-rds-postgres.ps1 `
  -Mode Inspect `
  -TerraformDirectory .\infrastructure\terraform\environments\qa `
  -AwsProfile alergoassist-qa `
  -ExpectedAccountId 072800617177 `
  -CaCertificatePath <path-to-rds-ca.pem> `
  -Port 15432
```

Set `PGHOSTADDR=127.0.0.1` for the SSH tunnel and keep the RDS hostname from `handoff` for certificate validation. Use `Validate` only after reviewing `Inspect`; it checks four own connections and twelve cross-service `CONNECT` denials.

## QA RDS cost window

Stopping is an AWS operational action, not a Terraform change. Use the RDS instance identifier from the approved Terraform handoff and run these commands from an authorized operator environment:

```powershell
aws rds stop-db-instance --db-instance-identifier <qa-rds-instance-id> --no-cli-pager
aws rds wait db-instance-stopped --db-instance-identifier <qa-rds-instance-id>

aws rds start-db-instance --db-instance-identifier <qa-rds-instance-id> --no-cli-pager
aws rds wait db-instance-available --db-instance-identifier <qa-rds-instance-id>
```

RDS automatically restarts a stopped DB instance after seven consecutive days. Storage, backups, snapshots, logs and Secrets Manager charges can remain while compute is stopped. Record the stop time, schedule the start before the seven-day limit, and verify TLS, Flyway history and application reconnection after startup. Do not use `terraform count = 0`, `destroy` or state operations to stop QA RDS.
