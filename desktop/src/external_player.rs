//! Hands the current stream to another installed video player. Only fixed
//! players and HTTP(S) stream URLs are accepted, never a path or command line.

use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::process::Command as Process;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "kebab-case")]
pub enum ExternalPlayer {
    Vlc,
    Iina,
    Infuse,
    Mpv,
    #[serde(rename = "potplayer")]
    PotPlayer,
    MpcHc,
}

const ALL: [ExternalPlayer; 6] = [
    ExternalPlayer::Iina,
    ExternalPlayer::Vlc,
    ExternalPlayer::Infuse,
    ExternalPlayer::Mpv,
    ExternalPlayer::PotPlayer,
    ExternalPlayer::MpcHc,
];

/// Players found when the app started, in menu order.
pub fn installed() -> Vec<ExternalPlayer> {
    ALL.into_iter().filter(|player| launcher(*player).is_some()).collect()
}

/// Starts the player without waiting for it. The URL must already be validated.
pub fn open(player: ExternalPlayer, url: &str) {
    let Some(launch) = launcher(player) else {
        log::warn!("external player {player:?} is not installed");
        return;
    };
    let (program, args) = launch.command(url);
    match Process::new(&program).args(&args).spawn() {
        Ok(mut child) => {
            // Reap the short-lived `open` helper or the player when it exits.
            let _ = std::thread::Builder::new()
                .name("external-player".into())
                .spawn(move || { let _ = child.wait(); });
        }
        Err(error) => log::warn!("could not start external player {player:?}: {error}"),
    }
}

#[allow(dead_code)] // Only the macOS scheme links encode.
/// Percent-encodes everything but RFC 3986 unreserved characters. Players read
/// the query with URL components, which do not turn `+` into a space.
fn encode(url: &str) -> String {
    url.bytes().map(|byte| match byte {
        b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'.' | b'_' | b'~' => (byte as char).to_string(),
        _ => format!("%{byte:02X}"),
    }).collect()
}

#[allow(dead_code)] // Each platform uses only some launch kinds.
enum Launch {
    /// A macOS app bundle, opened through Launch Services.
    Bundle(&'static str),
    /// A URL scheme that the player registers.
    Scheme(fn(&str) -> String),
    /// A player executable that takes the URL as its last argument.
    Executable(PathBuf, &'static [&'static str]),
}

impl Launch {
    fn command(&self, url: &str) -> (PathBuf, Vec<String>) {
        match self {
            Launch::Bundle(id) => ("/usr/bin/open".into(), vec!["-b".into(), (*id).into(), url.into()]),
            Launch::Scheme(build) => (opener(), vec![build(url)]),
            Launch::Executable(path, flags) => {
                let mut args: Vec<String> = flags.iter().map(|flag| (*flag).into()).collect();
                args.push(url.into());
                (path.clone(), args)
            }
        }
    }
}

fn opener() -> PathBuf {
    if cfg!(target_os = "macos") { "/usr/bin/open".into() } else { "xdg-open".into() }
}

#[allow(dead_code)]
fn iina_link(url: &str) -> String { format!("iina://weblink?url={}", encode(url)) }
#[allow(dead_code)]
fn infuse_link(url: &str) -> String { format!("infuse://x-callback-url/play?url={}", encode(url)) }

#[cfg(target_os = "macos")]
fn launcher(player: ExternalPlayer) -> Option<Launch> {
    fn app(names: &[&str]) -> bool {
        let home = std::env::var_os("HOME").map(PathBuf::from);
        let roots = [Some(PathBuf::from("/Applications")), Some(PathBuf::from("/Applications/Setapp")), home.map(|home| home.join("Applications"))];
        roots.into_iter().flatten().any(|root| names.iter().any(|name| root.join(name).is_dir()))
    }
    match player {
        ExternalPlayer::Vlc if app(&["VLC.app"]) => Some(Launch::Bundle("org.videolan.vlc")),
        ExternalPlayer::Iina if app(&["IINA.app"]) => Some(Launch::Scheme(iina_link)),
        ExternalPlayer::Infuse if app(&["Infuse.app", "Infuse 8.app", "Infuse 7.app"]) => Some(Launch::Scheme(infuse_link)),
        _ => None,
    }
}

#[cfg(windows)]
fn launcher(player: ExternalPlayer) -> Option<Launch> {
    let program_files = ["ProgramFiles", "ProgramW6432", "ProgramFiles(x86)", "LOCALAPPDATA"]
        .into_iter()
        .filter_map(std::env::var_os)
        .map(PathBuf::from)
        .collect::<Vec<_>>();
    let installed = |paths: &[&str]| {
        program_files.iter()
            .flat_map(|root| paths.iter().map(move |path| root.join(path)))
            .find(|path| path.is_file())
    };
    match player {
        ExternalPlayer::Vlc => installed(&[r"VideoLAN\VLC\vlc.exe"]).map(|path| Launch::Executable(path, &[])),
        ExternalPlayer::PotPlayer => installed(&[r"DAUM\PotPlayer\PotPlayerMini64.exe", r"DAUM\PotPlayer\PotPlayerMini.exe", r"PotPlayer\PotPlayerMini64.exe"])
            .map(|path| Launch::Executable(path, &[])),
        ExternalPlayer::MpcHc => installed(&[r"MPC-HC\mpc-hc64.exe", r"MPC-HC\mpc-hc.exe"]).map(|path| Launch::Executable(path, &[])),
        ExternalPlayer::Mpv => on_path("mpv.exe").map(|path| Launch::Executable(path, &["--force-window=immediate", "--"])),
        ExternalPlayer::Iina | ExternalPlayer::Infuse => None,
    }
}

#[cfg(not(any(windows, target_os = "macos")))]
fn launcher(player: ExternalPlayer) -> Option<Launch> {
    match player {
        ExternalPlayer::Vlc => on_path("vlc").map(|path| Launch::Executable(path, &[])),
        ExternalPlayer::Mpv => on_path("mpv").map(|path| Launch::Executable(path, &["--force-window=immediate", "--"])),
        _ => None,
    }
}

#[cfg(not(target_os = "macos"))]
fn on_path(name: &str) -> Option<PathBuf> {
    std::env::split_paths(&std::env::var_os("PATH")?)
        .map(|dir| dir.join(name))
        .find(|path| path.is_file())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scheme_links_encode_the_whole_stream_url() {
        let url = "https://example.com/a b.mkv?token=1&x=[2]";
        assert_eq!(iina_link(url), "iina://weblink?url=https%3A%2F%2Fexample.com%2Fa%20b.mkv%3Ftoken%3D1%26x%3D%5B2%5D");
        assert!(infuse_link(url).starts_with("infuse://x-callback-url/play?url=https%3A%2F%2F"));
    }

    #[test]
    fn player_names_match_the_web_client() {
        for (player, name) in [(ExternalPlayer::Vlc, "vlc"), (ExternalPlayer::PotPlayer, "potplayer"), (ExternalPlayer::MpcHc, "mpc-hc"), (ExternalPlayer::Iina, "iina")] {
            assert_eq!(serde_json::to_string(&player).unwrap(), format!("\"{name}\""));
        }
    }
}
