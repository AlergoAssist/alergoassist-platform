use url::{Host, Url};

pub fn parse(
    profile: Option<&str>,
    identity: Option<&str>,
    patient: Option<&str>,
) -> Result<(Url, Url), &'static str> {
    let local = match profile {
        Some("local") => true,
        Some("qa" | "production") => false,
        _ => return Err("Set ALERGOASSIST_DESKTOP_ENV to local, qa, or production"),
    };
    let identity = endpoint(identity, local, "http://127.0.0.1:8081")
        .ok_or("Invalid or missing ALERGOASSIST_DESKTOP_IDENTITY_URL")?;
    let patient = endpoint(patient, local, "http://127.0.0.1:8082")
        .ok_or("Invalid or missing ALERGOASSIST_DESKTOP_PATIENT_URL")?;
    Ok((identity, patient))
}

fn endpoint(value: Option<&str>, local: bool, default: &str) -> Option<Url> {
    let value = value.or_else(|| local.then_some(default))?;
    if value
        .chars()
        .any(|ch| ch.is_whitespace() || ch.is_control() || matches!(ch, '\\' | '@'))
    {
        return None;
    }
    let mut url = Url::parse(value).ok()?;
    let loopback = match url.host()? {
        Host::Ipv4(ip) => ip.is_loopback(),
        Host::Ipv6(ip) => ip.is_loopback(),
        Host::Domain(_) => false,
    };
    if (url.scheme() != "https" && !(local && url.scheme() == "http" && loopback))
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return None;
    }
    // A named API Gateway stage can precede the service path.
    let stage = url.path().strip_prefix('/')?.trim_end_matches('/');
    if stage.len() > 64
        || !stage
            .bytes()
            .all(|ch| ch.is_ascii_alphanumeric() || matches!(ch, b'_' | b'-'))
    {
        return None;
    }
    url.set_path(&format!("/{stage}"));
    Some(url)
}

pub fn appointment(profile: &str, value: Option<&str>) -> Result<Option<Url>, &'static str> {
    let local = profile == "local";
    if !local && value.is_none() {
        return Ok(None);
    }
    endpoint(value, local, "http://127.0.0.1:8083")
        .map(Some)
        .ok_or("Invalid ALERGOASSIST_DESKTOP_APPOINTMENT_URL")
}

pub fn consultation(profile: &str, value: Option<&str>) -> Result<Option<Url>, &'static str> {
    let local = profile == "local";
    if !local && value.is_none() {
        return Ok(None);
    }
    endpoint(value, local, "http://127.0.0.1:8085")
        .map(Some)
        .ok_or("Invalid ALERGOASSIST_DESKTOP_CONSULTATION_GRPC_WEB_URL")
}

#[cfg(test)]
mod tests {
    use super::{consultation, parse};

    #[test]
    fn cleartext_requires_explicit_local_profile_and_loopback_ip() {
        assert!(parse(None, None, None).is_err());
        assert!(parse(Some("local"), None, None).is_ok());
        for profile in ["local", "qa", "production"] {
            assert!(parse(Some(profile), Some("http://example.invalid"), None).is_err());
        }
        assert!(parse(
            Some("qa"),
            Some("http://127.0.0.1:8081"),
            Some("https://example.invalid")
        )
        .is_err());
    }

    #[test]
    fn accepts_https_and_normalizes_the_gateway_stage() {
        let (identity, _) = parse(
            Some("qa"),
            Some("https://example.invalid/qa/"),
            Some("https://example.invalid/qa"),
        )
        .unwrap();
        assert_eq!(identity.path(), "/qa");
        for host in [
            "https://user@example.invalid",
            "https://example.invalid/?search=value",
            "https://example.invalid/#fragment",
            "https://example.invalid/qa/other",
        ] {
            assert!(parse(
                Some("production"),
                Some(host),
                Some("https://example.invalid")
            )
            .is_err());
        }
    }

    #[test]
    fn validates_consultation_with_the_same_profile_restrictions() {
        assert_eq!(
            consultation("local", None).unwrap().unwrap().as_str(),
            "http://127.0.0.1:8085/"
        );
        assert!(consultation("qa", Some("http://127.0.0.1:8085")).is_err());
        assert!(consultation("production", Some("https://example.invalid/qa")).is_ok());
    }
}
