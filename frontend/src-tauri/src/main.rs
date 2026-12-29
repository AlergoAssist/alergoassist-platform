#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod api;
mod credentials;
mod endpoints;

use tauri::{webview::NewWindowResponse, Manager, WebviewWindowBuilder};

fn main() {
    let profile = env!("ALERGOASSIST_DESKTOP_ENV");
    let (identity, patient) = endpoints::parse(
        Some(profile),
        option_env!("ALERGOASSIST_DESKTOP_IDENTITY_URL"),
        option_env!("ALERGOASSIST_DESKTOP_PATIENT_URL"),
    )
    .expect("Desktop endpoint configuration was invalid");
    let appointment =
        endpoints::appointment(profile, option_env!("ALERGOASSIST_DESKTOP_APPOINTMENT_URL"))
            .expect("Desktop appointment endpoint configuration was invalid");
    let consultation = endpoints::consultation(
        profile,
        option_env!("ALERGOASSIST_DESKTOP_CONSULTATION_GRPC_WEB_URL"),
    )
    .expect("Desktop consultation endpoint configuration was invalid");
    let vault = credentials::Vault::new(&format!("com.alergoassist.desktop/{profile}/{identity}"));

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.unminimize();
                let _ = window.set_focus();
            }
        }))
        .manage(
            api::Api::new(identity, patient, appointment, consultation)
                .expect("Could not initialize the desktop HTTP client"),
        )
        .manage(vault)
        .setup(|app| {
            let window = &app.config().app.windows[0];
            let app_origin = if tauri::is_dev() {
                app.config()
                    .build
                    .dev_url
                    .as_ref()
                    .expect("Desktop dev URL is missing")
                    .origin()
            } else {
                url::Url::parse("https://tauri.localhost").unwrap().origin()
            };
            WebviewWindowBuilder::from_config(app, window)?
                .on_navigation(move |url| url.origin() == app_origin)
                .on_new_window(|_, _| NewWindowResponse::Deny)
                .build()?;
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            api::request_api,
            api::request_grpc_web,
            credentials::read_refresh,
            credentials::write_refresh,
            credentials::clear_refresh
        ])
        .run(tauri::generate_context!())
        .expect("Could not start AlergoAssist Desktop");
}
