//! Lightweight GitHub Releases update checker shared by Windows and Android.

use std::path::Path;
use std::time::Duration;

use serde::Deserialize;
use tokio::io::AsyncWriteExt;

use crate::{CoreError, Result};

/// Primary update manifest hosted on Bilvro's Vercel CDN (no GitHub API rate limit).
pub const VERSION_MANIFEST_URL: &str = "https://bilvro.vercel.app/version.json";

/// Fallback public GitHub Releases API endpoint for Bilvro's latest release.
pub const GITHUB_LATEST_RELEASE_URL: &str =
    "https://api.github.com/repos/Mohammadhabibullah0070/bilvro/releases/latest";

const CHECK_TIMEOUT: Duration = Duration::from_secs(8);

/// Metadata for an available newer release.
#[derive(Debug, Clone, Deserialize)]
pub struct UpdateInfo {
    pub version: String,
    #[serde(default)]
    pub notes: String,
    #[serde(default)]
    pub html_url: String,
    #[serde(default)]
    pub apk_url: Option<String>,
    #[serde(default)]
    pub apk_blake3: Option<String>,
    #[serde(default)]
    pub windows_zip_url: Option<String>,
    #[serde(default)]
    pub windows_zip_blake3: Option<String>,
}

#[derive(Debug, Deserialize)]
struct GithubRelease {
    tag_name: String,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[derive(Debug, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
}

/// Parse a version string like `"v0.1.2"`, `"0.1.2"`, or `"0.1.2-beta.1"` into `(major, minor, patch)`.
fn parse_semver_triple(raw: &str) -> Option<(u64, u64, u64)> {
    let trimmed = raw.trim().trim_start_matches(['v', 'V']);
    let core = trimmed.split(['-', '+']).next()?;
    let mut parts = core.split('.');
    let major = parts.next()?.parse::<u64>().ok()?;
    let minor = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    let patch = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    Some((major, minor, patch))
}

/// Return `true` when `latest` represents a strictly newer version than `current`.
pub fn is_newer_version(current: &str, latest: &str) -> bool {
    match (parse_semver_triple(current), parse_semver_triple(latest)) {
        (Some(cur), Some(lat)) => lat > cur,
        _ => false,
    }
}

/// Trim release notes into a concise preview suitable for an in-app update dialog.
fn format_release_notes(body: Option<&str>) -> String {
    let raw = body.unwrap_or("").trim();
    if raw.is_empty() {
        return "Bug fixes and performance improvements.".into();
    }
    let cleaned: Vec<&str> = raw
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .take(6)
        .collect();
    let joined = cleaned.join("\n");
    if joined.chars().count() > 360 {
        let mut s: String = joined.chars().take(357).collect();
        s.push_str("...");
        s
    } else {
        joined
    }
}

/// Query Bilvro's update manifest (with GitHub Releases API fallback) for a newer version.
///
/// Returns `Ok(Some(info))` when a newer release exists, `Ok(None)` when already
/// up to date, and `Err(...)` when both endpoints fail.
pub async fn check_latest_update(current_version: &str) -> Result<Option<UpdateInfo>> {
    let client = reqwest::Client::builder()
        .timeout(CHECK_TIMEOUT)
        .build()
        .map_err(|e| CoreError::Protocol(format!("update check failed: {e}")))?;

    // 1. Primary: Vercel CDN manifest (unlimited, zero rate-limit risk)
    if let Ok(resp) = client
        .get(VERSION_MANIFEST_URL)
        .header("Accept", "application/json")
        .header("User-Agent", format!("Bilvro/{current_version}"))
        .send()
        .await
        && resp.status().is_success()
        && let Ok(mut manifest) = resp.json::<UpdateInfo>().await
    {
        if !is_newer_version(current_version, &manifest.version) {
            return Ok(None);
        }
        manifest.version = manifest
            .version
            .trim()
            .trim_start_matches(['v', 'V'])
            .to_owned();
        manifest.notes = format_release_notes(Some(&manifest.notes));
        return Ok(Some(manifest));
    }

    // 2. Fallback: GitHub Releases API
    let resp = client
        .get(GITHUB_LATEST_RELEASE_URL)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", format!("Bilvro/{current_version}"))
        .send()
        .await
        .map_err(|_| CoreError::Protocol("No internet connection or server unreachable".into()))?;

    let status = resp.status().as_u16();
    if status == 403 || status == 429 {
        return Err(CoreError::Protocol(
            "Too many checks right now — try again in a few minutes".into(),
        ));
    }
    if !resp.status().is_success() {
        return Err(CoreError::Protocol(format!(
            "Update server unavailable (HTTP {status})"
        )));
    }

    let release: GithubRelease = resp
        .json()
        .await
        .map_err(|e| CoreError::Protocol(format!("invalid update response: {e}")))?;

    if !is_newer_version(current_version, &release.tag_name) {
        return Ok(None);
    }

    let mut apk_url = None;
    let mut windows_zip_url = None;
    for asset in &release.assets {
        let lower = asset.name.to_ascii_lowercase();
        if lower.ends_with(".apk") && apk_url.is_none() {
            apk_url = Some(asset.browser_download_url.clone());
        } else if lower.contains("windows") && lower.ends_with(".zip") && windows_zip_url.is_none()
        {
            windows_zip_url = Some(asset.browser_download_url.clone());
        }
    }

    let version = release
        .tag_name
        .trim()
        .trim_start_matches(['v', 'V'])
        .to_owned();

    Ok(Some(UpdateInfo {
        version,
        notes: format_release_notes(release.body.as_deref()),
        html_url: release.html_url,
        apk_url,
        apk_blake3: None,
        windows_zip_url,
        windows_zip_blake3: None,
    }))
}

/// Verify a downloaded update file against an expected lowercase hex BLAKE3 digest.
pub async fn verify_file_blake3(path: &Path, expected_hex: &str) -> Result<()> {
    let expected = expected_hex.trim().to_ascii_lowercase();
    if expected.is_empty() {
        return Ok(());
    }
    let path_owned = path.to_path_buf();
    let actual = tokio::task::spawn_blocking(move || -> Result<String> {
        use std::io::Read;
        let mut file = std::fs::File::open(&path_owned)?;
        let mut hasher = blake3::Hasher::new();
        let mut buf = vec![0u8; 256 * 1024];
        loop {
            let n = file.read(&mut buf)?;
            if n == 0 {
                break;
            }
            hasher.update(&buf[..n]);
        }
        Ok(hasher.finalize().to_hex().to_string())
    })
    .await
    .map_err(|e| CoreError::Protocol(format!("checksum task failed: {e}")))??;

    if actual != expected {
        return Err(CoreError::IntegrityMismatch(
            "Update file failed integrity check — please try again.".into(),
        ));
    }
    Ok(())
}

/// Download a release asset to `dest`, invoking `on_progress(downloaded, total)` periodically.
pub async fn download_file_with_progress<F>(
    url: &str,
    dest: &Path,
    mut on_progress: F,
) -> Result<()>
where
    F: FnMut(u64, u64),
{
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(300))
        .build()
        .map_err(|e| CoreError::Protocol(format!("download client failed: {e}")))?;

    let mut resp = client
        .get(url)
        .header("User-Agent", "Bilvro-Updater")
        .send()
        .await
        .map_err(|e| CoreError::Protocol(format!("download failed: {e}")))?;

    if !resp.status().is_success() {
        return Err(CoreError::Protocol(format!(
            "download server returned HTTP {}",
            resp.status().as_u16()
        )));
    }

    let total = resp.content_length().unwrap_or(0);
    if let Some(parent) = dest.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }
    let mut file = tokio::fs::File::create(dest).await?;
    let mut downloaded: u64 = 0;
    let mut last_pct: i32 = -1;

    loop {
        let chunk = match resp.chunk().await {
            Ok(Some(c)) => c,
            Ok(None) => break,
            Err(e) => {
                drop(file);
                let _ = tokio::fs::remove_file(dest).await;
                return Err(CoreError::Protocol(format!("download interrupted: {e}")));
            }
        };
        if let Err(e) = file.write_all(&chunk).await {
            drop(file);
            let _ = tokio::fs::remove_file(dest).await;
            return Err(e.into());
        }
        downloaded = downloaded.saturating_add(chunk.len() as u64);
        if total > 0 {
            let pct = ((downloaded.saturating_mul(100)) / total) as i32;
            if pct != last_pct {
                last_pct = pct;
                on_progress(downloaded, total);
            }
        }
    }
    if let Err(e) = file.flush().await {
        drop(file);
        let _ = tokio::fs::remove_file(dest).await;
        return Err(e.into());
    }
    if downloaded == 0 {
        drop(file);
        let _ = tokio::fs::remove_file(dest).await;
        return Err(CoreError::Protocol("downloaded file was empty".into()));
    }
    on_progress(downloaded, total.max(downloaded));
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compares_semver_versions_accurately() {
        assert!(is_newer_version("0.1.0", "v0.1.1"));
        assert!(is_newer_version("0.1.0", "0.2.0"));
        assert!(is_newer_version("0.9.9", "1.0.0"));
        assert!(is_newer_version("0.1.2", "v0.1.10"));
        assert!(!is_newer_version("0.1.0", "v0.1.0"));
        assert!(!is_newer_version("0.2.0", "v0.1.9"));
        assert!(!is_newer_version("0.1.0", "invalid"));
    }

    #[test]
    fn formats_empty_and_long_notes() {
        assert_eq!(
            format_release_notes(None),
            "Bug fixes and performance improvements."
        );
        let long = "a".repeat(500);
        let formatted = format_release_notes(Some(&long));
        assert!(formatted.ends_with("..."));
        assert!(formatted.chars().count() <= 360);
    }
}
