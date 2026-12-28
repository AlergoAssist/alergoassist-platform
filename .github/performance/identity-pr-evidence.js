import http from "k6/http";
import { check } from "k6";
import { Rate } from "k6/metrics";

const expectedStatus = new Rate("expected_status");
const transportErrors = new Rate("transport_errors");
const anonymousStatus = new Rate("anonymous_status");
const authenticatedStatus = new Rate("authenticated_status");
const rate = Number(__ENV.AA_K6_RATE || 20);
const duration = __ENV.AA_K6_DURATION || "60s";
const preAllocatedVUs = Number(__ENV.AA_K6_PREALLOCATED_VUS || 20);
const maxVUs = Number(__ENV.AA_K6_MAX_VUS || 50);
const minimumRequests = Number(__ENV.AA_K6_MIN_REQUESTS || 1200);
const authenticatedRate = Number(__ENV.AA_K6_AUTHENTICATED_RATE || 2);
const authenticatedPreAllocatedVUs = Number(__ENV.AA_K6_AUTHENTICATED_PREALLOCATED_VUS || 5);
const authenticatedMaxVUs = Number(__ENV.AA_K6_AUTHENTICATED_MAX_VUS || 10);
const minimumAuthenticatedRequests = Number(__ENV.AA_K6_MIN_AUTHENTICATED_REQUESTS || 120);

http.setResponseCallback(http.expectedStatuses(200, 401));

export const options = {
  scenarios: {
    identity_api: {
      executor: "constant-arrival-rate",
      exec: "anonymous",
      rate,
      timeUnit: "1s",
      duration,
      preAllocatedVUs,
      maxVUs,
    },
    identity_authenticated_api: {
      executor: "constant-arrival-rate",
      exec: "authenticated",
      rate: authenticatedRate,
      timeUnit: "1s",
      duration,
      preAllocatedVUs: authenticatedPreAllocatedVUs,
      maxVUs: authenticatedMaxVUs,
    },
  },
  thresholds: {
    checks: ["rate==1"],
    expected_status: ["rate==1"],
    anonymous_status: ["rate==1"],
    authenticated_status: ["rate==1"],
    transport_errors: ["rate==0"],
    http_req_failed: ["rate==0"],
    dropped_iterations: ["count==0"],
    http_reqs: [`count>=${minimumRequests}`],
    "http_reqs{scenario:identity_authenticated_api}": [`count>=${minimumAuthenticatedRequests}`],
    http_req_duration: ["p(95)<1000"],
  },
};

export function setup() {
  const origin = __ENV.BASE_URL;
  const password = __ENV.IDENTITY_LOAD_PASSWORD;
  if (!/^http:\/\/127\.0\.0\.1:[0-9]{1,5}$/.test(origin) || !password) {
    throw new Error("Start the disposable Identity fixture in Load mode.");
  }
  const response = http.post(
    `${origin}/api/v1/auth/login`,
    JSON.stringify({ username: "validation-admin", password }),
    {
      headers: {
        "Content-Type": "application/json",
        "X-Identity-Client": "native",
      },
      timeout: "5s",
    },
  );
  const token = response.status === 200 ? response.json("accessToken") : null;
  if (typeof token !== "string" || !token) {
    throw new Error(`Synthetic Identity login failed (HTTP ${response.status}).`);
  }
  return { origin, token };
}

function recordTransport(response) {
  transportErrors.add(response.status === 0);
}

export function anonymous({ origin }) {
  const response = http.get(`${origin}/api/v1/auth/me`, {
    tags: { name: "identity_anonymous_me" },
    timeout: "5s",
  });
  expectedStatus.add(response.status === 401);
  recordTransport(response);
  check(response, {
    "Identity anonymous endpoint rejects without credentials": (result) => result.status === 401,
  });
  anonymousStatus.add(response.status === 401);
}

export function authenticated({ origin, token }) {
  const response = http.get(`${origin}/api/v1/auth/me`, {
    headers: { Authorization: `Bearer ${token}` },
    tags: { name: "identity_authenticated_me" },
    timeout: "5s",
  });
  expectedStatus.add(response.status === 200);
  recordTransport(response);
  check(response, {
    "Identity authenticated endpoint returns the profile": (result) => result.status === 200,
  });
  authenticatedStatus.add(response.status === 200);
}
