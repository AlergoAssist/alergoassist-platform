# Backend bootstrap contract

This phase does not initialize a real backend and does not create AWS resources.

Each root uses a partial S3 backend. The operator must provide the backend values during a future, approved `terraform init`:

| Root | Required state key pattern |
| --- | --- |
| `shared` | `alergoassist/shared/<approved-scope>.tfstate` |
| `qa` | `alergoassist/qa-v2/platform.tfstate` |
| `qa-releases` | `alergoassist/qa-v2/releases.tfstate` |
| `qa-web` | `alergoassist/qa-v2/web.tfstate` |
| `prod` | `alergoassist/prod/platform.tfstate` |

The approved backend bucket must be owned by the intended account, private, versioned, encrypted, protected by Block Public Access, restricted to TLS, and isolated by root/operator permissions. S3 lockfiles are enabled in the root configuration.

The exhausted QA account, its old state bucket, state key, lineage and recovery copies must not be reused. The `authorized_account_id` variable is required for QA, QA releases and QA web hosting. The AWS provider's `allowed_account_ids` is derived from that variable and remains the account-identity guardrail.

Before any future initialization, record outside the repository:

- the approved AWS account ID;
- the approved backend bucket name;
- the root-specific state key;
- the operator role and its S3/KMS permissions;
- the state recovery and retention policy.

Do not put credentials, secrets, plans or backend credentials in Terraform source or committed variable files.
