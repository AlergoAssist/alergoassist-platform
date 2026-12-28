import http from "k6/http";
import { check } from "k6";
import { Rate } from "k6/metrics";

const expectedStatus = new Rate("expected_status");
const transportErrors = new Rate("transport_errors");
const rate = Number(__ENV.AA_K6_RATE || 20);
const duration = __ENV.AA_K6_DURATION || "60s";
const preAllocatedVUs = Number(__ENV.AA_K6_PREALLOCATED_VUS || 20);
const maxVUs = Number(__ENV.AA_K6_MAX_VUS || 50);
const minimumRequests = Number(__ENV.AA_K6_MIN_REQUESTS || 1200);

http.setResponseCallback(http.expectedStatuses(401));

export const options = {
  scenarios: {
    identity_api: {
      executor: "constant-arrival-rate",
      rate,
      timeUnit: "1s",
      duration,
      preAllocatedVUs,
      maxVUs,
    },
  },
  thresholds: {
    checks: ["rate==1"],
    expected_status: ["rate==1"],
    transport_errors: ["rate==0"],
    http_req_failed: ["rate==0"],
    dropped_iterations: ["count==0"],
    http_reqs: [`count>=${minimumRequests}`],
    http_req_duration: ["p(95)<1000"],
  },
};

export default function () {
  const response = http.get(`${__ENV.BASE_URL}/api/v1/auth/me`, {
    timeout: "5s",
  });
  expectedStatus.add(response.status === 401);
  transportErrors.add(response.status === 0);
  check(response, {
    "Identity anonymous endpoint rejects without credentials": (result) =>
      result.status === 401,
  });
}
