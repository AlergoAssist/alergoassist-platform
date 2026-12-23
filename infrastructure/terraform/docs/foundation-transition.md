# Foundation transition strategy

## Current roots retained

- `environments/shared` remains independent and unchanged.
- `environments/qa` and `environments/prod` continue to call `modules/environment`.
- `environments/qa-releases` continues to own the private, versioned release bucket.
- `environments/qa-web` continues to call `modules/web-hosting`.
- The existing microservice catalog remains in `.github/qa-services.json`; this phase does not create another catalog.

## Foundation added in this phase

`modules/platform` is a real contract module. It validates the environment name, the explicit authorized account ID and the QA active/inactive mode, then passes normalized non-secret metadata to the existing environment module. It does not create AWS resources.

The existing environment module now understands `qa_mode`:

- `active` preserves the current `start_fargate` behavior;
- `inactive` forces task and Application Auto Scaling capacity to zero;
- inactive mode does not destroy databases, secrets, VPCs, buckets or Terraform state.

The roots use partial S3 backend configuration. Future operators must supply the new backend bucket and root-specific key explicitly. No remote backend was initialized in this phase.

## Planned modules, not created yet

The following names are architectural targets only. They are intentionally not empty modules and are not created until their resources are in scope:

`platform`, `network`, `security`, `app-cluster`, `data-host`, `database`, `load-balancer`, `api-gateway`, `ecr`, `secrets`, `parameters`, `web-hosting`, `storage`.

Existing functional code stays in place until a later change can replace it with equivalent behavior and acceptance criteria.

## Next controlled transition

1. Approve the replacement QA account and backend bucket outside Terraform.
2. Validate provider/account identity with a local configuration only.
3. Decide which existing network and database resources, if any, belong to the replacement account.
4. Introduce only the first non-empty target module required by the next approved capability.
5. Keep microservice image/release deployment independent from platform state.
6. Do not import or move state without a separate approval and migration plan.
