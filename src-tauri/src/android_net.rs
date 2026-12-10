//! Android mobile-plugin registration (Tauri 2 pattern, as in PocketLibrary).
//! The Kotlin side is `NetPlugin` in gen/android (io.github.yeahitsmeagain.kf32fpv).

#[cfg(target_os = "android")]
pub mod android {
    use serde::de::DeserializeOwned;
    use serde_json::Value;
    use tauri::plugin::{Builder, PluginHandle, TauriPlugin};
    use tauri::{AppHandle, Manager};

    /// The registered Kotlin bridge, kept in app state for commands.
    pub struct NetPluginHandle(pub PluginHandle<tauri::Wry>);

    pub fn plugin() -> TauriPlugin<tauri::Wry> {
        Builder::<tauri::Wry, ()>::new("kf32-net")
            .setup(|app, api| {
                let handle =
                    api.register_android_plugin("io.github.yeahitsmeagain.kf32fpv", "NetPlugin")?;
                app.manage(NetPluginHandle(handle));
                Ok(())
            })
            .build()
    }

    pub async fn call<T: DeserializeOwned>(
        app: &AppHandle,
        command: &str,
        payload: Value,
    ) -> Result<T, String> {
        let handle = app
            .try_state::<NetPluginHandle>()
            .map(|s| s.0.clone())
            .ok_or_else(|| "Android network plugin is not registered".to_string())?;
        handle
            .run_mobile_plugin_async::<T>(command, payload)
            .await
            .map_err(|e| e.to_string())
    }

    /// Bounded plugin call: a Kotlin task that never settles its invoke
    /// (stuck socket, queued behind a long-running command on the plugin's
    /// single executor) must degrade to a diagnosable error here instead of
    /// hanging the awaiting UI forever. The native task may still finish in
    /// the background; its late result is simply discarded.
    pub async fn call_with_timeout<T: DeserializeOwned>(
        app: &AppHandle,
        command: &str,
        payload: Value,
        timeout_secs: u64,
    ) -> Result<T, String> {
        match tokio::time::timeout(
            std::time::Duration::from_secs(timeout_secs),
            call::<T>(app, command, payload),
        )
        .await
        {
            Ok(r) => r,
            Err(_) => Err(format!(
                "native plugin call '{command}' did not answer within {timeout_secs}s \
                 (it may be busy or stuck; retry in a moment)"
            )),
        }
    }
}
