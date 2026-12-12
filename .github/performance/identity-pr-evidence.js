import http from "k6/http";
import { check, sleep } from "k6";

export const options = {
  vus: 2,
  duration: "30s",
  maxRedirects: 0,
  thresholds: {
    checks: ["rate==1"],
    "http_req_duration{name:identity_me}": ["p(95)<1000"],
  },
};

export function setup() {
  const origin = __ENV.IDENTITY_LOAD_ORIGIN;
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
      tags: { name: "identity_login" },
      timeout: "5s",
    },
  );
  const token = response.status === 200 ? response.json("accessToken") : null;
  if (typeof token !== "string" || !token) {
    throw new Error(`Synthetic Identity login failed (HTTP ${response.status}).`);
  }
  return { origin, token };
}

export default function ({ origin, token }) {
  const response = http.get(`${origin}/api/v1/auth/me`, {
    headers: { Authorization: `Bearer ${token}` },
    tags: { name: "identity_me" },
    timeout: "5s",
  });
  check(response, {
    "Identity returns the authenticated profile": (result) => result.status === 200,
  });
  sleep(1);
}
