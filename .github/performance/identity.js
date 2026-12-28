import http from "k6/http";
import { check, Rate } from "k6";

const expectedResponses = new Rate("expected_responses");
const transportOk = new Rate("transport_ok");

export const options = {
  scenarios: {
    identity_api: {
      executor: "constant-arrival-rate",
      rate: 20,
      timeUnit: "1s",
      duration: "60s",
      preAllocatedVUs: 20,
      maxVUs: 50,
    },
  },
  thresholds: {
    checks: ["rate==1"],
    expected_responses: ["rate==1"],
    transport_ok: ["rate==1"],
    dropped_iterations: ["count==0"],
    http_reqs: ["count>=1200"],
    http_req_duration: ["p(95)<1000"],
  },
};

export default function () {
  const response = http.get(`${__ENV.BASE_URL}/api/v1/auth/me`, {
    timeout: "5s",
  });
  expectedResponses.add(response.status === 401);
  transportOk.add(response.error_code === 0);
  check(response, {
    "Identity anonymous endpoint rejects without credentials": (result) =>
      result.status === 401,
  });
}
