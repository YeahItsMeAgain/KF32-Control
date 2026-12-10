//! Headless core for KF32 FPV: the car's wire protocol plus a small
//! rolling diagnostics log. Intentionally free of Tauri/Android deps so
//! the protocol is host-testable exactly like PocketLibrary's `core/`.

pub mod avi;
pub mod diagnostics;
pub mod jpeg_header;
pub mod protocol;
