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

The script accepts Consultation for QA preparation and applies the same isolated, idempotent role and database contract. It rejects Consultation outside QA. This bootstrap does not authorize publication or deployment; the CI catalog and QA workflow keep `deployable=false` gated separately.

The runtime secret contract contains no generated values in this repository. Each service requires `db_password`, `jwt_public_pem`, `rds_ca_pem`, `server_keystore_b64` and `server_keystore_password`. Identity additionally requires `jwt_private_pem`; its Active Directory fields (`ad_truststore_b64`, `ad_truststore_password`, `ad_bind_principal`, `ad_bind_password`) are required only when AD integration is enabled. Appointment requires `identity_tls_truststore_b64` and `identity_tls_truststore_password`; Patient uses `identity_tls_truststore_b64` only when its private CA option is enabled. Consultation requires `appointment_tls_truststore_b64`, `grpc_certificate_pem` and `grpc_private_key_pem`. Its Envoy secret separately requires `consultation_grpc_ca_pem`.

## QA RDS cost window

Stopping is an AWS operational action, not a Terraform change. Use the RDS instance identifier from the approved Terraform handoff and run these commands from an authorized operator environment:

```powershell
aws rds stop-db-instance --db-instance-identifier <qa-rds-instance-id> --no-cli-pager
aws rds wait db-instance-stopped --db-instance-identifier <qa-rds-instance-id>

aws rds start-db-instance --db-instance-identifier <qa-rds-instance-id> --no-cli-pager
aws rds wait db-instance-available --db-instance-identifier <qa-rds-instance-id>
```

RDS automatically restarts a stopped DB instance after seven consecutive days. Storage, backups, snapshots, logs and Secrets Manager charges can remain while compute is stopped. Record the stop time, schedule the start before the seven-day limit, and verify TLS, Flyway history and application reconnection after startup. Do not use `terraform count = 0`, `destroy` or state operations to stop QA RDS.
