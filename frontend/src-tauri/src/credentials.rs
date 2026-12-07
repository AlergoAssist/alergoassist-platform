use std::{mem, ptr, slice};

use serde::{Deserialize, Serialize};
use tauri::State;
use windows_sys::Win32::{
    Foundation::{GetLastError, ERROR_NOT_FOUND},
    Security::Credentials::{
        CredDeleteW, CredFree, CredReadW, CredWriteW, CREDENTIALW, CRED_MAX_CREDENTIAL_BLOB_SIZE,
        CRED_PERSIST_LOCAL_MACHINE, CRED_TYPE_GENERIC,
    },
};

const STORAGE_ERROR: &str = "Windows Credential Manager operation failed";

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct RefreshCredential {
    refresh_token: String,
    session_expires_at: u64,
}

impl RefreshCredential {
    fn is_valid(&self) -> bool {
        self.session_expires_at > 0
            && self.session_expires_at <= 8_640_000_000_000_000
            && self.refresh_token.len() == 43
            && self
                .refresh_token
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
    }
}

pub struct Vault {
    target: Vec<u16>,
}

impl Vault {
    pub fn new(target: &str) -> Self {
        Self {
            target: target.encode_utf16().chain([0]).collect(),
        }
    }

    fn read(&self) -> Result<Option<RefreshCredential>, &'static str> {
        let mut raw = ptr::null_mut();
        // Windows owns the credential and its blob until CredFree is called.
        let credential = unsafe {
            if CredReadW(self.target.as_ptr(), CRED_TYPE_GENERIC, 0, &mut raw) == 0 {
                return if GetLastError() == ERROR_NOT_FOUND {
                    Ok(None)
                } else {
                    Err(STORAGE_ERROR)
                };
            }
            let record = &*raw;
            let size = record.CredentialBlobSize;
            let parsed = if size > 0
                && size <= CRED_MAX_CREDENTIAL_BLOB_SIZE
                && !record.CredentialBlob.is_null()
            {
                let bytes = slice::from_raw_parts(record.CredentialBlob, size as usize);
                serde_json::from_slice::<RefreshCredential>(bytes)
                    .ok()
                    .filter(RefreshCredential::is_valid)
            } else {
                None
            };
            CredFree(raw.cast());
            parsed
        };
        if credential.is_none() {
            self.clear()?;
        }
        Ok(credential)
    }

    fn write(&self, credential: RefreshCredential) -> Result<(), &'static str> {
        if !credential.is_valid() {
            return Err(STORAGE_ERROR);
        }
        let mut blob = serde_json::to_vec(&credential).map_err(|_| STORAGE_ERROR)?;
        // CredWriteW consumes these buffers synchronously and copies them into the user vault.
        let result = unsafe {
            let mut record: CREDENTIALW = mem::zeroed();
            record.Type = CRED_TYPE_GENERIC;
            record.TargetName = self.target.as_ptr().cast_mut();
            record.CredentialBlobSize = blob.len() as u32;
            record.CredentialBlob = blob.as_mut_ptr();
            record.Persist = CRED_PERSIST_LOCAL_MACHINE;
            CredWriteW(&record, 0)
        };
        if result == 0 {
            Err(STORAGE_ERROR)
        } else {
            Ok(())
        }
    }

    fn clear(&self) -> Result<(), &'static str> {
        // An already-absent credential is a successful logout cleanup.
        if unsafe {
            CredDeleteW(self.target.as_ptr(), CRED_TYPE_GENERIC, 0) == 0
                && GetLastError() != ERROR_NOT_FOUND
        } {
            return Err(STORAGE_ERROR);
        }
        Ok(())
    }
}

#[tauri::command]
pub fn read_refresh(vault: State<'_, Vault>) -> Result<Option<RefreshCredential>, &'static str> {
    vault.read()
}

#[tauri::command]
pub fn write_refresh(
    vault: State<'_, Vault>,
    credential: RefreshCredential,
) -> Result<(), &'static str> {
    vault.write(credential)
}

#[tauri::command]
pub fn clear_refresh(vault: State<'_, Vault>) -> Result<(), &'static str> {
    vault.clear()
}

#[cfg(test)]
mod tests {
    use super::{RefreshCredential, Vault};

    #[test]
    fn persists_replaces_and_removes_a_disposable_windows_credential() {
        use std::time::{SystemTime, UNIX_EPOCH};

        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let target = format!(
            "com.alergoassist.desktop.test/{}/{nonce}",
            std::process::id()
        );
        struct Fixture(Vault);
        impl Drop for Fixture {
            fn drop(&mut self) {
                let _ = self.0.clear();
            }
        }
        let fixture = Fixture(Vault::new(&target));
        let vault = &fixture.0;
        assert!(vault.read().unwrap().is_none());
        for marker in ["A", "B"] {
            let credential = RefreshCredential {
                refresh_token: marker.repeat(43),
                session_expires_at: 2_000_000_000_000,
            };
            vault.write(credential).unwrap();
            let stored = Vault::new(&target).read().unwrap().unwrap();
            assert!(stored.refresh_token == marker.repeat(43));
            assert_eq!(stored.session_expires_at, 2_000_000_000_000);
        }
        vault.clear().unwrap();
        vault.clear().unwrap();
        assert!(vault.read().unwrap().is_none());
    }
}
