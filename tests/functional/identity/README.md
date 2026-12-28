
# Identity Service functional tests

This suite exercises the running Identity Service through its native HTTP client contract. Use the Postman v2.1 collection for interactive checks or the PowerShell runner for repeatable execution and sanitized reports.

| Mode | Folders | Requests | Assertions |
| --- | --- | ---: | ---: |
| Local | Health and readiness, Local authentication, User management and RBAC, Session lifecycle, Observability | 48 | 236 |
| LiveAD | Health and readiness, Local authentication, Active Directory authentication, Observability | 21 | 100 |
| Collection | All six folders | 57 | 280 |

Counts include collection-wide checks. Local and LiveAD share the health, authentication, and observability requests.

## Prepare a disposable target

1. Use a separate local validation database. The existing AD validation fixture uses container `alergoassist-ad-validation-db`, database `identity_ad_validation`, and host port `15433`. Verify the running service's effective datasource before authorizing a run. Health checks can confirm service availability over HTTP, while datasource selection must be verified from the service configuration. Initial setup, key generation, and administrator bootstrap are described in the [Identity Service README](../../../backend/services/identity-service/README.md#manual-validation-setup).
2. Bind the API to loopback and enable Spring Boot's health probe groups with `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true`. In the service launch shell, use the `local` profile and `IDENTITY_ALLOW_INSECURE_LOCAL_HTTP=true` for the default loopback HTTP URL. Restart the validation service after changing its environment. The expected target responds `200` with `UP` at `/actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness`.
3. For Local mode, set `IDENTITY_AD_ENABLED=false`. For LiveAD, enable the configured adapter and establish the existing bastion tunnel. Use the authorized directory test account. The collection's defaults link `clinic-doctor` to `ad.doctor@ad.alergoassist.test`.
4. Install Node.js 22 or later and the repository-local Newman dependency. From the repository root, run:

```powershell
npm ci --prefix tests/functional/identity --ignore-scripts
```

Local mode creates a synthetic doctor, assistant, and nurse with a new suffix per run. Mutations target these accounts. The existing local administrator is used to authorize requests. The synthetic accounts remain in the disposable database for inspection. Reset only a database created expressly for these tests.

LiveAD mode creates the configured application account if necessary. If provisioning returns a conflict, subsequent requests require an exact application username match, an active directory provider with the `DOCTOR` role, and successful sign-in. A separate attempt with a fresh application username must be rejected because the directory GUID is already linked. The collection never changes roles, passwords, or status on an existing AD-backed account. It makes one deliberately invalid directory password attempt after a successful bind and refresh. Account for the directory's lockout policy when scheduling repeated live runs.

## Run with Newman

From the repository root, choose one:

```powershell
./scripts/testing/run-identity-functional-tests.ps1 -Mode Local -ConfirmDisposable
./scripts/testing/run-identity-functional-tests.ps1 -Mode LiveAD -ConfirmDisposable
```

On Windows hosts with a restricted default PowerShell execution policy, launch the trusted local script with a process-only policy:

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/testing/run-identity-functional-tests.ps1 -Mode Local -ConfirmDisposable
```

The default API origin is `http://localhost:8081` and the administrator username is `validation-admin`. Pass `-BaseUrl` for another loopback port and `-AdminUsername`, `-AdAppUsername`, or `-AdDirectoryAccount` for another test account. The client header is `X-Identity-Client: native`. The runner accepts HTTPS with normal certificate validation.

The script checks availability before prompting for passwords with masked input. Newman receives them through its input stream and keeps the environment and tokens in memory. The runner never creates a credential export. Reports under `test-results/identity` contain only fixed names, HTTP status codes, and assertion results. Use `-ReportDirectory` to direct them elsewhere. A failed assertion, skipped or incomplete run, dependency failure, or unavailable target produces a non-zero exit code. The runner stops at the first failure to avoid sending dependent requests with invalid state.

## GitHub Actions

The [Identity PR Evidence workflow](../../../.github/workflows/identity-pr-evidence.yml) runs on pull requests targeting `main`. A lightweight job compares the PR head with its merge base. On relevant changes, **Identity - Build and Tests** runs Maven Verify, the Identity Docker build, and Newman with Java 21 and Node.js 24. It installs the locked Newman dependencies with `npm ci --ignore-scripts`. The **Identity - Load Tests** job downloads the verified JAR from `identity-ci-jar` and runs k6 without rebuilding the service. The final **Identity Evidence** check reports the result for every eligible PR.

The [PR fixture script](../../../scripts/testing/run-identity-pr-evidence.ps1) starts PostgreSQL 16.16 with an in-memory data directory and a dynamically assigned loopback port. It generates an RSA keypair and synthetic database and administrator passwords for each run. The service uses the disposable database for both application data and Flyway, runs from a temporary directory with AD disabled, and must report readiness within 90 seconds. Newman must complete **49 requests and 241 passing assertions** with the current QA collection, including access to the protected profile using the JWT returned by refresh rotation.

The k6 step starts a separate fixture and validates the anonymous Identity endpoint with a constant arrival rate of 20 requests per second for 60 seconds by default, plus the authenticated profile endpoint with a synthetic JWT at 2 requests per second. HTTP 401 and 200 are the only expected responses for their respective scenarios; transport errors, dropped iterations and unexpected statuses fail the run, and p95 must remain below 1,000 ms. Each fixture stops its Java process, removes its database container and temporary files, and restores the process environment.

GitHub attempts to upload `identity-junit` (Surefire XML), `identity-newman` (sanitized JSON), and `identity-k6` (`k6-summary.json`) even after a failed run. Reports are available for 7 days when generated.

Run these commands from the repository root with Docker, Java 21, Maven, Node.js 24, PowerShell, and k6 installed.

```powershell
npm ci --prefix tests/functional/identity --ignore-scripts
mvn -B -ntp -f backend/pom.xml -pl services/identity-service -am verify
./scripts/testing/run-identity-pr-evidence.ps1
./scripts/testing/run-identity-pr-evidence.ps1 -Mode Load
```

Pass `-JarPath` to use an already packaged executable JAR. LiveAD remains a separate manual run. The CI install still reports the documented dependency audit findings below.

## Run with Postman

1. Import `collections/identity.postman_collection.json` and `environments/disposable.postman_environment.json`. Select the imported environment and confirm its loopback URL points to the disposable target.
2. Fill the password fields only in your local environment. Keep auto-follow redirects off and cookie handling disabled. Set `allowDisposableWrites` to `true` only for this target. Choose `Local` or `LiveAD` in `runMode`.
3. Run the matching folders together in the listed collection order with a single iteration. Tokens and synthetic identifiers live in the collection run's local scope. Keep Postman's **Keep variable values** option off. Use Newman for shareable reports and clear local credential values after interactive use.

## Dependency audit

The npm audit on November 29, 2026 reported 19 findings before remediation (1 critical, 12 high, 6 moderate) and 6 afterward (0 critical, 5 high, 1 moderate). Newman 6.2.3 still produced 19 findings on its own. The reduction comes from scoped overrides for `flatted`, `handlebars`, `jose`, `lodash`, `node-forge`, `qs`, `underscore`, and `uuid`. UUID 11.1.1 retains the CommonJS `v4()` API used by this tree.

| Remaining advisory | Exposure in this suite and upstream fix needed |
| --- | --- |
| [Faker GHSA-qxc2-j82w-r537](https://github.com/advisories/GHSA-qxc2-j82w-r537), high | Postman Collection loads Faker 5.5.3 and uses its legacy locale export and methods. The collection uses `$guid`, which Postman implements with UUID, and does not call the affected Faker template helper. Use only the checked-in collection and trusted scripts and environment values. The Postman SDK needs to migrate its Faker API before adopting the patched release. |
| [csv-parse GHSA-8cw4-87c7-c6xx](https://github.com/advisories/GHSA-8cw4-87c7-c6xx), moderate | Newman loads version 4.16.3 and expects a callable CommonJS export. The patched version 7 uses a named parser export. This runner supplies no CSV iteration data. Keep external iteration files out of credentialed runs until Newman updates its parser integration. |

npm also reports four inherited high findings on Newman, Postman Runtime, Postman Sandbox, and Postman Collection. Rerun `npm audit --prefix tests/functional/identity` when refreshing the lockfile and remove overrides once the upstream packages carry the fixes. Run the suite with `npm ci --ignore-scripts` in a least-privilege disposable environment. Sanitized reports limit what is written to disk, while the running test process still handles credentials in memory. Keep live credentials out of standard CI and untrusted runs.

## Manual directory outage and account-state validation

Use the disposable application database and a directory account whose state changes are approved. Follow the native login and refresh examples in the [Identity Service README](../../../backend/services/identity-service/README.md#provision-and-sign-in-with-postman).

1. **Connectivity loss.** Open a directory session and keep its current refresh token in local secret storage. Stop only the local SSH forward for this test. Directory login and refresh should return a generic `401`, and local administrator login should continue to work. Observe the directory operation timer for a failure outcome.
2. **Recovery.** Restore the local forward and retry the same refresh token before the session deadline. It should rotate successfully. A successful refresh replaces the saved token.
3. **Disabled account and revocation.** With the tunnel up, open a fresh session for an approved disposable AD account. Have an authorized directory operator disable that account. Verify login and refresh both return `401`. The refresh attempt revokes that session. After the operator re-enables the account, the old refresh token should still fail and a fresh login should succeed. Previously issued access tokens may remain valid until their expiry. The automated suite performs no directory state changes.
4. **Application-side deactivation.** Independently, an application administrator can set an approved test application's linked user to `INACTIVE` with `PATCH /api/v1/users/{id}/status`. Existing application sessions should fail refresh. This test changes the application account in the disposable database only.
