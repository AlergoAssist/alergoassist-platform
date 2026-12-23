# S3 storage and web migration contract

The existing QA release bucket is reused as the private storage boundary for Web ingress material, frontend release artifacts, APK/desktop installers and backups. No second release/artifact bucket is created in this phase.

The approved prefixes are:

| Prefix | Purpose | Retention |
| --- | --- | --- |
| `web-ingress/` | Versioned Cloudflare CA material used by the existing Web path | Preserved by the release lifecycle rules |
| `artifacts/` | React/Vite bundles, APKs, desktop installers and build outputs | Configurable, default 365 days |
| `backups/` | Application or export backups | Configurable, default 365 days |

The bucket remains private, blocks public access, enforces bucket-owner object ownership, uses SSE-S3 and versioning, denies insecure transport and prevents forced destruction. The lifecycle rules apply only to `artifacts/` and `backups/`; Web ingress objects are not expired automatically.

## Frontend migration boundary

Cloudflare Pages and its Functions remain unchanged. Static files can eventually be uploaded to the versioned release bucket, but S3 is not a replacement for Pages Functions: it cannot execute the current proxy/authentication behavior or synthesize CSRF and cookie responses. The migration must preserve HTTPS, JWT handling, cookies, CSRF, CORS and gRPC-Web by keeping the approved API Gateway/ALB path or introducing an explicitly approved edge/application proxy in a later phase. No such proxy is added here.

The existing CloudFront implementation remains available for the approved HTTPS edge, but is now explicit opt-in. With `enable_cloudfront = false` (the default), the module creates only the private S3 controls and no CloudFront distribution, function, trust store or cache policy. Enabling it requires the approved ACM certificate, hostnames, versioned CA and release SHA.

## CI/CD handoff

Future CI/CD may upload immutable release objects under the approved prefixes and publish the SHA/version as a separate deployment input. Workflows are not modified in this phase. Terraform state buckets and state keys remain root-specific and outside this release/artifact bucket contract.
