use std::collections::BTreeMap;
use std::time::Duration;

use reqwest::{header, redirect, Client, Method, Url};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tauri::State;
use uuid::Uuid;

const RESPONSE_LIMIT: usize = 4 * 1024 * 1024;
const API_ERROR: &str = "The desktop API request failed";

pub struct Api {
    client: Client,
    identity: Url,
    patient: Url,
    appointment: Option<Url>,
    consultation: Option<Url>,
}

impl Api {
    pub fn new(
        identity: Url,
        patient: Url,
        appointment: Option<Url>,
        consultation: Option<Url>,
    ) -> reqwest::Result<Self> {
        let client = Client::builder()
            .connect_timeout(Duration::from_secs(4))
            .timeout(Duration::from_secs(10))
            .min_tls_version(reqwest::tls::Version::TLS_1_2)
            .redirect(redirect::Policy::none())
            .retry(reqwest::retry::never())
            .no_proxy()
            .build()?;
        Ok(Self {
            client,
            identity,
            patient,
            appointment,
            consultation,
        })
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Request {
    method: String,
    path: String,
    json: Option<Value>,
    access_token: Option<String>,
    idempotency_key: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Response {
    status: u16,
    content_type: Option<String>,
    body: Option<String>,
}

#[derive(PartialEq, Eq, Debug)]
enum Route {
    NativeAuth,
    Identity,
    Patient,
    Appointment,
    Consultation,
}

fn uuid(segment: &str) -> bool {
    segment.len() == 36 && Uuid::parse_str(segment).is_ok()
}

fn resolve_route<'a>(method: &str, target: &'a str) -> Option<(Route, &'a str, Option<&'a str>)> {
    if target.len() > 8192
        || target
            .chars()
            .any(|ch| ch.is_whitespace() || ch.is_control() || matches!(ch, '#' | '\\'))
    {
        return None;
    }
    let (path, query) = target
        .split_once('?')
        .map_or((target, None), |(path, query)| (path, Some(query)));
    if let Some(method_name) = path.strip_prefix("/grpc/consultation/") {
        if method == "POST"
            && matches!(
                method_name,
                "alergoassist.consultation.v1.ConsultationApi/CreateDraft"
                    | "alergoassist.consultation.v1.ConsultationApi/Get"
                    | "alergoassist.consultation.v1.ConsultationApi/UpdateDraft"
                    | "alergoassist.consultation.v1.ConsultationApi/Complete"
            )
            && query.is_none()
        {
            return Some((Route::Consultation, path, None));
        }
        return None;
    }
    let parts: Vec<_> = path.strip_prefix("/api/v1/")?.split('/').collect();
    // Enforce the SPA's public REST contract again at the IPC trust boundary.
    let route = match (method, parts.as_slice()) {
        ("POST", ["auth", "login" | "refresh"]) => Route::NativeAuth,
        ("GET", ["auth", "me"] | ["users" | "roles" | "permissions"] | ["users", "doctors"])
        | ("POST", ["auth", "logout" | "logout-all"] | ["users"] | ["users", "active-directory"])
        | ("PUT", ["users", "me", "password"]) => Route::Identity,
        ("GET" | "PUT", ["users", id])
        | ("GET", ["roles", id])
        | ("PATCH", ["users", id, "status"])
        | ("PUT", ["users", id, "roles"])
            if uuid(id) =>
        {
            Route::Identity
        }
        ("GET" | "POST", ["patients"]) => Route::Patient,
        ("GET" | "PUT", ["patients", id])
        | ("PATCH", ["patients", id, "status"])
        | ("PUT", ["patients", id, "assignment"])
        | ("GET", ["patients", id, "assignments"])
            if uuid(id) =>
        {
            Route::Patient
        }
        ("GET" | "POST", ["appointments"])
        | ("GET", ["appointments", "availability" | "patients"]) => Route::Appointment,
        ("GET" | "PUT", ["appointments", id])
        | ("GET", ["appointments", id, "availability" | "history" | "patient"])
        | ("PATCH", ["appointments", id, "status"])
        | ("GET" | "PUT", ["appointments", "schedules", id])
        | ("POST", ["appointments", "schedules", id, "exceptions"])
            if uuid(id) =>
        {
            Route::Appointment
        }
        ("PUT" | "DELETE", ["appointments", "schedules", id, "exceptions", exception])
            if uuid(id) && uuid(exception) =>
        {
            Route::Appointment
        }
        _ => return None,
    };
    Some((route, path, query))
}

impl Api {
    async fn send(&self, request: Request) -> Result<Response, &'static str> {
        let (route, path, query) =
            resolve_route(&request.method, &request.path).ok_or(API_ERROR)?;
        let mut url = match route {
            Route::Patient => &self.patient,
            Route::Appointment => self.appointment.as_ref().ok_or(API_ERROR)?,
            _ => &self.identity,
        }
        .clone();
        url.set_path(&format!("{}{path}", url.path().trim_end_matches('/')));
        url.set_query(query);

        let method = Method::from_bytes(request.method.as_bytes()).map_err(|_| API_ERROR)?;
        if method == Method::GET && request.json.is_some() {
            return Err(API_ERROR);
        }
        let mut call = self
            .client
            .request(method, url)
            .header(header::ACCEPT, "application/json, application/problem+json")
            .header(header::CACHE_CONTROL, "no-store");
        if matches!(route, Route::Identity | Route::NativeAuth) {
            call = call.header("X-Identity-Client", "native");
        }
        if route == Route::Appointment && path == "/api/v1/appointments" && request.method == "POST"
        {
            let key = request
                .idempotency_key
                .filter(|key| {
                    !key.is_empty() && key.len() <= 128 && key.bytes().all(|b| b.is_ascii_graphic())
                })
                .ok_or(API_ERROR)?;
            call = call.header("Idempotency-Key", key);
        }
        if route != Route::NativeAuth {
            let token = request
                .access_token
                .filter(|token| !token.is_empty() && token.len() <= 8192)
                .ok_or(API_ERROR)?;
            call = call.bearer_auth(token);
        }
        if let Some(body) = request.json {
            call = call.json(&body);
        }

        let mut response = call.send().await.map_err(|_| API_ERROR)?;
        let status = response.status();
        if status.is_redirection() || status.is_informational() || status.as_u16() > 599 {
            return Err(API_ERROR);
        }
        let content_type = response
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|value| value.to_str().ok())
            .map(str::to_owned);
        let body = if matches!(status.as_u16(), 204 | 205) {
            None
        } else {
            if response
                .content_length()
                .is_some_and(|size| size > RESPONSE_LIMIT as u64)
            {
                return Err(API_ERROR);
            }
            let mut bytes = Vec::new();
            while let Some(chunk) = response.chunk().await.map_err(|_| API_ERROR)? {
                if bytes.len() + chunk.len() > RESPONSE_LIMIT {
                    return Err(API_ERROR);
                }
                bytes.extend_from_slice(&chunk);
            }
            Some(String::from_utf8(bytes).map_err(|_| API_ERROR)?)
        };
        Ok(Response {
            status: status.as_u16(),
            content_type,
            body,
        })
    }

    async fn send_grpc_web(&self, request: GrpcRequest) -> Result<GrpcResponse, &'static str> {
        let (route, path, query) =
            resolve_route(&request.method, &request.path).ok_or(API_ERROR)?;
        if route != Route::Consultation || query.is_some() {
            return Err(API_ERROR);
        }
        let mut url = self.consultation.as_ref().ok_or(API_ERROR)?.clone();
        url.set_path(&format!("{}{path}", url.path().trim_end_matches('/')));
        let token = request
            .access_token
            .filter(|token| !token.is_empty() && token.len() <= 8192)
            .ok_or(API_ERROR)?;
        let mut call = self
            .client
            .post(url)
            .header(header::ACCEPT, "application/grpc-web+proto")
            .header(header::CONTENT_TYPE, "application/grpc-web+proto")
            .bearer_auth(token)
            .body(request.body);
        for name in ["x-grpc-web", "grpc-timeout", "x-correlation-id"] {
            if let Some(value) = request.headers.get(name) {
                if value.len() > 256 || value.chars().any(|ch| ch.is_control()) {
                    return Err(API_ERROR);
                }
                call = call.header(name, value);
            }
        }
        let mut response = call.send().await.map_err(|_| API_ERROR)?;
        let status = response.status();
        if status.is_redirection() || status.is_informational() || status.as_u16() > 599 {
            return Err(API_ERROR);
        }
        if response
            .content_length()
            .is_some_and(|size| size > RESPONSE_LIMIT as u64)
        {
            return Err(API_ERROR);
        }
        let content_type = response
            .headers()
            .get(header::CONTENT_TYPE)
            .and_then(|value| value.to_str().ok())
            .map(str::to_owned);
        let headers = response
            .headers()
            .iter()
            .filter(|(name, _)| *name == "grpc-status" || *name == "grpc-message")
            .filter_map(|(name, value)| {
                value
                    .to_str()
                    .ok()
                    .map(|value| (name.to_string(), value.to_owned()))
            })
            .collect();
        let mut body = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| API_ERROR)? {
            if body.len() + chunk.len() > RESPONSE_LIMIT {
                return Err(API_ERROR);
            }
            body.extend_from_slice(&chunk);
        }
        Ok(GrpcResponse {
            status: status.as_u16(),
            content_type,
            headers,
            body,
        })
    }
}

#[tauri::command]
pub async fn request_api(api: State<'_, Api>, request: Request) -> Result<Response, &'static str> {
    api.send(request).await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct GrpcRequest {
    method: String,
    path: String,
    body: Vec<u8>,
    access_token: Option<String>,
    headers: BTreeMap<String, String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GrpcResponse {
    status: u16,
    content_type: Option<String>,
    headers: BTreeMap<String, String>,
    body: Vec<u8>,
}

#[tauri::command]
pub async fn request_grpc_web(
    api: State<'_, Api>,
    request: GrpcRequest,
) -> Result<GrpcResponse, &'static str> {
    api.send_grpc_web(request).await
}

#[cfg(test)]
mod tests {
    use super::{resolve_route, Api, Request, Route};
    use std::{
        io::{BufRead, BufReader, Write},
        net::TcpListener,
        thread,
        time::Duration,
    };
    use url::Url;

    #[test]
    fn enforces_service_method_and_path() {
        let id = "00000000-0000-4000-8000-000000000001";
        assert_eq!(
            resolve_route("POST", "/api/v1/auth/refresh").unwrap().0,
            Route::NativeAuth
        );
        assert_eq!(
            resolve_route("GET", "/api/v1/users?search=fixture%20user"),
            Some((
                Route::Identity,
                "/api/v1/users",
                Some("search=fixture%20user")
            ))
        );
        assert_eq!(
            resolve_route("PUT", &format!("/api/v1/patients/{id}/assignment"))
                .unwrap()
                .0,
            Route::Patient
        );
        assert_eq!(
            resolve_route(
                "DELETE",
                &format!("/api/v1/appointments/schedules/{id}/exceptions/{id}")
            )
            .unwrap()
            .0,
            Route::Appointment
        );
        assert_eq!(
            resolve_route(
                "POST",
                "/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft"
            )
            .unwrap()
            .0,
            Route::Consultation
        );
        for (method, target) in [
            ("DELETE", "/api/v1/users"),
            ("GET", "/internal/v1/appointments/patients"),
            ("GET", "/api/v1/patients/invalid"),
            ("GET", "/api/v1/patients/%2e%2e/actuator"),
            ("GET", "/api/v1/users?x=#fragment"),
            ("POST", "/api/v1/auth/login/../refresh"),
            ("GET", "//foreign.invalid/api/v1/users"),
            ("GET", "https://foreign.invalid/api/v1/users"),
            ("GET", "/internal/v1/users"),
            ("GET", "/actuator/health"),
            (
                "GET",
                "/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Get",
            ),
            ("POST", "/grpc/consultation/unknown/Method"),
            (
                "POST",
                "/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Get?x=1",
            ),
        ] {
            assert!(resolve_route(method, target).is_none());
        }
    }

    #[test]
    fn sends_the_native_identity_contract_without_following_redirects() {
        let server = TcpListener::bind("127.0.0.1:0").unwrap();
        let redirect_target = TcpListener::bind("127.0.0.1:0").unwrap();
        redirect_target.set_nonblocking(true).unwrap();
        let endpoint = Url::parse(&format!("http://{}/qa", server.local_addr().unwrap())).unwrap();
        let redirect_address = redirect_target.local_addr().unwrap();
        let upstream = thread::spawn(move || {
            server.set_nonblocking(true).unwrap();
            let deadline = std::time::Instant::now() + Duration::from_secs(5);
            let (mut socket, _) = loop {
                match server.accept() {
                    Ok(connection) => break connection,
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                        assert!(
                            std::time::Instant::now() < deadline,
                            "Local API did not connect"
                        );
                        thread::sleep(Duration::from_millis(10));
                    }
                    Err(error) => panic!("Local API listener failed: {error}"),
                }
            };
            socket.set_nonblocking(false).unwrap();
            socket
                .set_read_timeout(Some(Duration::from_secs(3)))
                .unwrap();
            let headers: Vec<_> = BufReader::new(&socket)
                .lines()
                .map(Result::unwrap)
                .take_while(|line| !line.is_empty())
                .collect();
            write!(socket, "HTTP/1.1 302 Found\r\nLocation: http://{redirect_address}/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").unwrap();
            headers
        });
        let api = Api::new(endpoint.clone(), endpoint, None, None).unwrap();
        let response = tauri::async_runtime::block_on(api.send(Request {
            method: "GET".into(),
            path: "/api/v1/auth/me".into(),
            json: None,
            access_token: Some("fixture-bearer".into()),
            idempotency_key: None,
        }));
        assert!(response.is_err());
        let headers = upstream.join().unwrap().join("\n").to_ascii_lowercase();
        assert!(headers.starts_with("get /qa/api/v1/auth/me http/1.1\n"));
        assert!(headers.contains("\nx-identity-client: native"));
        assert!(headers.contains("\nauthorization: bearer fixture-bearer"));
        for name in ["origin", "referer", "cookie", "x-csrf-token"] {
            assert!(!headers.contains(&format!("\n{name}:")));
        }
        assert_eq!(
            redirect_target.accept().err().unwrap().kind(),
            std::io::ErrorKind::WouldBlock
        );
    }
}
