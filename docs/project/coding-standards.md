# Coding standards

- Use descriptive English names for Terraform identifiers, variables, outputs and resource addresses.
- Keep modules focused on one responsibility and avoid duplicate catalogs or speculative abstractions.
- Prefer explicit contracts and typed inputs over hidden defaults when security or account boundaries are involved.
- Keep IAM and network permissions least-privilege and resource-scoped where the current inputs permit it.
- Use short Spanish comments only when they explain a non-obvious decision.
- Do not refactor existing code only for style during a phase with a narrower functional scope.
- Keep tests close to the module they protect and use mocked providers for offline behavior.
- Do not include credentials, secret payloads, generated provider directories or remote state in commits.
