import http from "k6/http";
import { check } from "k6";

export const options = {
  thresholds: {
    checks: ["rate==1"],
    http_req_duration: ["p(95)<1000"],
  },
};

export default function () {
  const response = http.get(`${__ENV.BASE_URL}/api/v1/patients?page=0&size=1`, {
    timeout: "5s",
  });
  check(response, {
    "Patient API rejects without credentials": (result) =>
      result.status === 401,
  });
}
