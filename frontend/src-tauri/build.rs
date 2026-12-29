#[path = "src/endpoints.rs"]
mod endpoints;

fn main() {
    let settings = [
        "ALERGOASSIST_DESKTOP_ENV",
        "ALERGOASSIST_DESKTOP_IDENTITY_URL",
        "ALERGOASSIST_DESKTOP_PATIENT_URL",
        "ALERGOASSIST_DESKTOP_APPOINTMENT_URL",
        "ALERGOASSIST_DESKTOP_CONSULTATION_GRPC_WEB_URL",
    ];
    for name in settings {
        println!("cargo:rerun-if-env-changed={name}");
    }
    let [profile, identity, patient, appointment, consultation] =
        settings.map(|name| std::env::var(name).ok());
    endpoints::parse(profile.as_deref(), identity.as_deref(), patient.as_deref())
        .unwrap_or_else(|message| panic!("{message}"));
    endpoints::appointment(
        profile.as_deref().unwrap_or_default(),
        appointment.as_deref(),
    )
    .unwrap_or_else(|message| panic!("{message}"));
    endpoints::consultation(
        profile.as_deref().unwrap_or_default(),
        consultation.as_deref(),
    )
    .unwrap_or_else(|message| panic!("{message}"));

    let commands = &[
        "request_api",
        "read_refresh",
        "write_refresh",
        "clear_refresh",
        "request_grpc_web",
    ];
    tauri_build::try_build(
        tauri_build::Attributes::new()
            .app_manifest(tauri_build::AppManifest::new().commands(commands)),
    )
    .expect("Tauri configuration could not be built");
}
