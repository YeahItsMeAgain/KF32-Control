//! Minimal rolling diagnostics log, modelled on PocketLibrary's
//! `core/src/diagnostics.rs` contract but std-only: append-only text
//! lines with caller-supplied timestamps, trimmed from the front when
//! the file grows past a byte cap. Secrets/passwords must never be
//! passed to `append` (same rule as PocketLibrary).

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};

/// Default caps: keep roughly the last 2 MB of log.
pub const DEFAULT_MAX_BYTES: usize = 2 * 1024 * 1024;
pub const DEFAULT_KEEP_LINES: usize = 4000;

#[derive(Debug, Clone)]
pub struct RollingLog {
    path: PathBuf,
    max_bytes: usize,
    keep_lines: usize,
}

impl RollingLog {
    pub fn new(path: impl Into<PathBuf>) -> Self {
        Self {
            path: path.into(),
            max_bytes: DEFAULT_MAX_BYTES,
            keep_lines: DEFAULT_KEEP_LINES,
        }
    }

    pub fn with_caps(path: impl Into<PathBuf>, max_bytes: usize, keep_lines: usize) -> Self {
        Self {
            path: path.into(),
            max_bytes,
            keep_lines,
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Append one line (`timestamp level event message` is the caller's
    /// formatting choice — kept dumb on purpose). Flushes every write so
    /// the last lines survive a crash, like the field diagnostic apps.
    pub fn append(&self, line: &str) -> std::io::Result<()> {
        if let Some(parent) = self.path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let mut f = OpenOptions::new()
            .create(true)
            .append(true)
            .open(&self.path)?;
        writeln!(f, "{line}")?;
        f.flush()?;
        self.trim_if_needed()
    }

    pub fn read_all(&self) -> String {
        fs::read_to_string(&self.path).unwrap_or_default()
    }

    pub fn byte_len(&self) -> usize {
        fs::metadata(&self.path)
            .map(|m| m.len() as usize)
            .unwrap_or(0)
    }

    fn trim_if_needed(&self) -> std::io::Result<()> {
        if self.byte_len() <= self.max_bytes {
            return Ok(());
        }
        let text = self.read_all();
        let lines: Vec<&str> = text.lines().collect();
        let keep_from = lines.len().saturating_sub(self.keep_lines);
        let mut kept = lines[keep_from..].join("\n");
        if !kept.is_empty() {
            kept.push('\n');
        }
        // Even a pathological single huge line gets truncated to the cap.
        if kept.len() > self.max_bytes {
            let cut = kept.len() - self.max_bytes;
            kept = kept[cut..].to_string();
        }
        fs::write(&self.path, kept)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_log(tag: &str) -> (RollingLog, PathBuf) {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("kf32-diag-{tag}-{nanos}"));
        let path = dir.join("kf32.log");
        (RollingLog::with_caps(&path, 200, 5), path)
    }

    #[test]
    fn append_and_read() {
        let (log, path) = temp_log("basic");
        log.append("[t] INFO start").unwrap();
        log.append("[t] RESULT x=1").unwrap();
        let text = log.read_all();
        assert!(text.contains("INFO start"));
        assert!(text.contains("RESULT x=1"));
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn trims_oldest_when_over_cap() {
        let (log, path) = temp_log("trim");
        for i in 0..60 {
            log.append(&format!("[t] line-{i:02} ------------------------------"))
                .unwrap();
        }
        let text = log.read_all();
        assert!(log.byte_len() <= 200 + 64, "len={}", log.byte_len());
        assert!(text.contains("line-59"), "newest kept: {text}");
        assert!(!text.contains("line-00"), "oldest dropped: {text}");
        let _ = fs::remove_file(&path);
    }
}
