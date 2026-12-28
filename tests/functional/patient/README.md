# Patient Service functional tests

The Phase 4A suite runs one Postman collection through Newman. Identity issues real access tokens for a bootstrap administrator and synthetic assistant, doctor and nurse accounts. The Patient service uses Identity's internal verification endpoint for assignment. The suite source lives in [patient-collection.cjs](patient-collection.cjs) and builds the Postman v2.1 collection in memory.

## Run locally

Use Java 21, Maven, Node.js 22 or later, PowerShell and a running local Docker engine with the `postgres:16.16` image already available. From the repository root, install the existing locked Newman dependency, package the services and run the fixture.

```powershell
npm ci --prefix tests/functional/identity --ignore-scripts
mvn -B -ntp -f backend/pom.xml -pl services/identity-service,services/patient-service -am "-DskipTests" package
$patientJar = Get-ChildItem backend/services/patient-service/target -Filter 'patient-service-*.jar' -File
./scripts/testing/run-identity-functional-ci.ps1 -PatientJarPath $patientJar.FullName
```

If both executable JARs are current, start with the `$patientJar` line. The script also accepts `-JarPath` to select an Identity JAR. On Windows with a restricted execution policy, invoke the last command through `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/testing/run-identity-functional-ci.ps1 -PatientJarPath $patientJar.FullName`.

The shared fixture starts both Java services on random loopback ports and gives each its own PostgreSQL container with an in-memory data directory. It generates disposable database and login passwords and an RSA key pair, disables Active Directory and the Patient outbox dispatcher, and cleans up its processes, containers and temporary files on exit. It uses the local PostgreSQL image and does not pull an image during Patient execution. The `-PatientJarPath` option selects the Patient suite.

## Coverage and results

| Area | Checks |
| --- | --- |
| Identity fixtures | Local JWT issuance for all four roles, two active doctors, an inactive doctor, and a synthetic nurse as a non-doctor target |
| Patient lifecycle | Adult and minor registration, guardian validation, name search, sorting, pagination, retrieval, demographic replacement, status changes, duplicate documents and stale versions |
| Authorization and privacy | Anonymous denial, administrator denial, assistant operations, doctor-scoped records and totals, and exact nurse projections on individual and list responses |
| Assignment | First assignment, same-doctor retry with a stale version, reassignment, paged history, closure on deactivation, and rejection of inactive, non-doctor and missing Identity records |
| Error contract | HTTP status, Problem Details media type and fields, generated correlation IDs, preservation of a valid correlation ID and replacement of a malformed one |

The expected run is **60 requests and 244 assertions**, including Identity fixture requests. Newman stops on the first failure. An incomplete run or failed assertion returns a nonzero exit code. JSON reports under `test-results/patient` contain checked-in request and assertion names, response status codes and counts. Credentials, JWTs and response bodies stay out of the reports.
