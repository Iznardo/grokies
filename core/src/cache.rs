use std::fs;
use std::io::Write;
use std::path::Path;

use tempfile::NamedTempFile;

use crate::model::{CoreError, WidgetSnapshot};

/// Persists a `WidgetSnapshot` atomically using a unique temporary file in the same
/// directory, fsynced before rename, so concurrent writers or sibling filenames never collide.
pub fn write_snapshot(path: &Path, snapshot: &WidgetSnapshot) -> Result<(), CoreError> {
    let parent = match path.parent() {
        Some(p) if !p.as_os_str().is_empty() => p,
        _ => Path::new("."),
    };
    fs::create_dir_all(parent)?;

    let serialized = serde_json::to_string(snapshot)?;
    let mut tmp = NamedTempFile::new_in(parent)?;
    tmp.write_all(serialized.as_bytes())?;
    tmp.as_file().sync_all()?;
    tmp.persist(path).map_err(|e| CoreError::Io(e.error))?;
    Ok(())
}

/// Reads a previously persisted `WidgetSnapshot`. Returns `Ok(None)` if no snapshot exists yet.
pub fn read_snapshot(path: &Path) -> Result<Option<WidgetSnapshot>, CoreError> {
    if !path.exists() {
        return Ok(None);
    }
    let raw = fs::read_to_string(path)?;
    let snapshot = serde_json::from_str(&raw)?;
    Ok(Some(snapshot))
}
