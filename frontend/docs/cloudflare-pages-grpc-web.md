# Cloudflare Pages gRPC-Web proxy

The Pages Function at `functions/api/[[path]].ts` accepts only the four Consultation methods:

```text
/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/{CreateDraft|Get|UpdateDraft|Complete}
```

It forwards binary `application/grpc-web+proto` POST requests to the configured `API_ORIGIN`, preserving the bearer token, gRPC-Web headers, `grpc-timeout`, correlation ID and binary response body. gRPC trailers remain encoded in the response body; HTTP trailers are not required. OPTIONS is answered locally with an explicit same-origin allowlist.

## Pages configuration

Configure these server-side values in the Pages project. Do not expose the secret in Vite variables or browser code.

| Variable | Purpose |
| --- | --- |
| `PAGES_WEB_ORIGIN` | Exact HTTPS origin of the Pages deployment. |
| `API_ORIGIN` | Exact HTTPS API origin that routes `/grpc/consultation/` to the Envoy listener on 8085. Use the assigned QA or production origin; do not invent a hostname. |
| `API_ORIGIN_SECRET` | QA-only protected origin header when the approved API path uses the existing execute-api bootstrap mechanism. |
| `API_MTLS` | Production server-side mTLS fetch binding, provisioned by the existing Pages/Cloudflare integration. |

The worker fails closed when the API origin is not HTTPS, does not exactly match its configured value, points to an unexpected execute-api host, or has an incomplete mTLS/origin-secret configuration. The existing REST routes retain their JSON-only body and response rules.

## Request path

```text
Browser gRPC-Web
  -> Cloudflare Pages Function (same-origin, JWT bearer)
  -> API_ORIGIN over HTTPS and the existing origin authentication
  -> ALB/API route /grpc/consultation/{proxy+}
  -> Envoy gRPC-Web listener :8085
  -> Consultation native gRPC TLS :9094
```

Android and Tauri continue using their native transports and configured origins; they do not use this Pages Function.

## Operational limits

The proxy does not buffer or decode protobuf bodies, but the effective request size, execution timeout and streaming behavior remain subject to the selected Cloudflare Pages/Workers plan. Verify those limits in the authorized Cloudflare account before enabling production traffic. The account-specific API origin, mTLS binding, Pages secret, route mapping and cache bypass cannot be validated while Cloudflare and AWS access are unavailable.
