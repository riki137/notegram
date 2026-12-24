#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::{
    collections::HashSet,
    fs::File,
    path::{Path, PathBuf},
    sync::Mutex,
    time::{Duration, Instant},
};
use tauri::{ipc::Response, webview::PageLoadEvent, AppHandle, Manager, State, WebviewUrl, WebviewWindowBuilder};
use tauri_plugin_opener::OpenerExt;
use tauri_plugin_window_state::StateFlags;

type Result<T> = std::result::Result<T, String>;

/// Files the user dropped on the window. The page may read these and nothing else on the disk.
#[derive(Default)]
struct Dropped(Mutex<HashSet<PathBuf>>);

struct Started(Instant);

/// The name comes from the server, so it must not be able to choose a folder.
fn safe_name(name: &str) -> String {
    let clean: String = name
        .chars()
        .map(|c| if c.is_control() || r#"/\:*?"<>|"#.contains(c) { '_' } else { c })
        .collect();
    let clean = clean.trim_matches(['.', ' ']).to_string();
    if clean.is_empty() { "file".into() } else { clean }
}

/// "photo.jpg", then "photo (1).jpg", and so on.
fn free_path(dir: &Path, name: &str) -> PathBuf {
    let name = safe_name(name);
    let (stem, ext) = match name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s.to_string(), format!(".{e}")),
        _ => (name.clone(), String::new()),
    };
    (0..)
        .map(|i| dir.join(if i == 0 { name.clone() } else { format!("{stem} ({i}){ext}") }))
        .find(|p| !p.exists())
        .expect("endless iterator")
}

fn download(url: &str, dir: &Path, name: &str) -> Result<PathBuf> {
    if !url.starts_with("https://") && !url.starts_with("http://") {
        return Err("Unsupported address".into());
    }
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let mut body = ureq::get(url).call().map_err(|e| e.to_string())?.into_reader();
    let path = free_path(dir, name);
    let written = File::create(&path).and_then(|mut f| std::io::copy(&mut body, &mut f));
    if let Err(e) = written {
        let _ = std::fs::remove_file(&path);
        return Err(e.to_string());
    }
    Ok(path)
}

/// Saves to the Downloads folder and shows the file there.
#[tauri::command(async)]
fn save_file(app: AppHandle, url: String, name: String) -> Result<()> {
    let dir = app.path().download_dir().map_err(|e| e.to_string())?;
    let path = download(&url, &dir, &name)?;
    // Not every Linux desktop can show a file in its folder. It is saved either way.
    let _ = app.opener().reveal_item_in_dir(path);
    Ok(())
}

/// Opens in the system's default app. The page only asks for this with documents and media.
#[tauri::command(async)]
fn open_file(app: AppHandle, url: String, name: String) -> Result<()> {
    let dir = app.path().app_cache_dir().map_err(|e| e.to_string())?.join("opened");
    let path = download(&url, &dir, &name)?;
    app.opener().open_path(path.to_string_lossy(), None::<&str>).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn open_link(app: AppHandle, url: String) -> Result<()> {
    if !url.starts_with("https://") && !url.starts_with("http://") {
        return Err("Unsupported address".into());
    }
    app.opener().open_url(url, None::<&str>).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn read_file(dropped: State<Dropped>, path: PathBuf) -> Result<Response> {
    if !dropped.0.lock().unwrap().contains(&path) {
        return Err("Not a dropped file".into());
    }
    std::fs::read(path).map(Response::new).map_err(|e| e.to_string())
}

/// The clipboard's image as PNG. WebKitGTK doesn't hand pasted images to web pages.
#[tauri::command(async)]
fn clipboard_image() -> Result<Response> {
    #[cfg(target_os = "linux")]
    {
        let image = arboard::Clipboard::new().and_then(|mut c| c.get_image()).map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        let mut png = png::Encoder::new(&mut out, image.width as u32, image.height as u32);
        png.set_color(png::ColorType::Rgba);
        png.set_depth(png::BitDepth::Eight);
        png.write_header()
            .and_then(|mut w| w.write_image_data(&image.bytes))
            .map_err(|e| e.to_string())?;
        Ok(Response::new(out))
    }
    #[cfg(not(target_os = "linux"))]
    Err("Not needed on this system".into())
}

/// Called when the page has put the messages on screen. `NOTEGRAM_TIMING=1` prints how long opening took.
#[tauri::command]
fn ready(started: State<Started>) {
    if std::env::var_os("NOTEGRAM_TIMING").is_some() {
        println!("messages on screen after {} ms", started.0.elapsed().as_millis());
    }
}

fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

#[cfg(feature = "tray")]
fn tray(app: &tauri::App) -> tauri::Result<()> {
    use tauri::{
        menu::{Menu, MenuItem},
        tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    };
    let open = MenuItem::with_id(app, "open", "Open Notegram", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
    TrayIconBuilder::new()
        .icon(app.default_window_icon().expect("the bundle has an icon").clone())
        .tooltip("Notegram")
        .menu(&Menu::with_items(app, &[&open, &quit])?)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, e| if e.id == "quit" { app.exit(0) } else { show(app) })
        .on_tray_icon_event(|tray, e| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
                show(tray.app_handle());
            }
        })
        .build(app)?;
    Ok(())
}

/// macOS starts everything in ~/Library/LaunchAgents at login. This entry opens the app without its window.
#[cfg(target_os = "macos")]
fn login_item(exe: &str) -> String {
    let exe = exe.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;");
    format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>io.github.riki137.notegram</string>
  <key>AssociatedBundleIdentifiers</key><string>io.github.riki137.notegram</string>
  <key>ProgramArguments</key><array><string>{exe}</string><string>--hidden</string></array>
  <key>RunAtLoad</key><true/>
  <key>ProcessType</key><string>Interactive</string>
</dict>
</plist>
"#
    )
}

/// Added once, the first time the app runs from an Applications folder. Whoever deletes the file or turns it off in
/// System Settings won't get it back.
#[cfg(target_os = "macos")]
fn start_at_login(app: &tauri::App) -> std::result::Result<(), Box<dyn std::error::Error>> {
    let exe = std::env::current_exe()?;
    let home = app.path().home_dir()?;
    if !exe.starts_with("/Applications") && !exe.starts_with(home.join("Applications")) {
        return Ok(());
    }
    let agents = home.join("Library/LaunchAgents");
    let plist = agents.join("io.github.riki137.notegram.plist");
    let added = app.path().app_data_dir()?.join("login-item-added");
    let wanted = login_item(exe.to_str().ok_or("path is not UTF-8")?);
    // An entry that is still there follows the app when it moves between the two folders.
    let write = if added.exists() { std::fs::read_to_string(&plist).is_ok_and(|now| now != wanted) } else { true };
    if write {
        std::fs::create_dir_all(&agents)?;
        std::fs::create_dir_all(app.path().app_data_dir()?)?;
        std::fs::write(&plist, wanted)?;
        std::fs::write(&added, "")?;
    }
    Ok(())
}

fn main() {
    let started = Started(Instant::now());
    // The Windows installer runs this once. The slowest parts of the first launch, reading the webview from the disk
    // and creating its profile, are then over before anyone opens the app.
    let warm = std::env::args().any(|a| a == "--warm");
    // Started by the system at login. The window is ready but not shown until someone opens the app.
    let hidden = std::env::args().any(|a| a == "--hidden");
    if warm {
        std::thread::spawn(|| {
            std::thread::sleep(Duration::from_secs(30));
            std::process::exit(0); // never holds up the installer
        });
    }
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| show(app)))
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_window_state::Builder::default().with_state_flags(StateFlags::all() - StateFlags::VISIBLE).build())
        .manage(Dropped::default())
        .manage(started)
        .invoke_handler(tauri::generate_handler![save_file, open_file, open_link, read_file, clipboard_image, ready])
        .setup(move |app| {
            if let Ok(dir) = app.path().app_cache_dir() {
                let _ = std::fs::remove_dir_all(dir.join("opened"));
            }
            let window = WebviewWindowBuilder::new(app, "main", WebviewUrl::default())
                .title("Notegram")
                .inner_size(480.0, 760.0)
                .min_inner_size(320.0, 400.0)
                .prevent_overflow() // a 768 px high laptop would hide the text field under the taskbar
                .center()
                .visible(!warm && !hidden)
                .on_page_load(move |window, page| {
                    if warm && page.event() == PageLoadEvent::Finished {
                        window.app_handle().exit(0);
                    }
                });
            // Everywhere but Linux the page receives dropped files itself, exactly as in a browser.
            #[cfg(not(target_os = "linux"))]
            let window = window.disable_drag_drop_handler();
            window.build()?;
            #[cfg(feature = "tray")]
            if !warm {
                tray(app)?;
            }
            #[cfg(target_os = "macos")]
            if let Err(e) = start_at_login(app) {
                eprintln!("Notegram won't start at login: {e}");
            }
            Ok(())
        })
        .on_window_event(|window, event| match event {
            tauri::WindowEvent::DragDrop(tauri::DragDropEvent::Drop { paths, .. }) => {
                window.state::<Dropped>().0.lock().unwrap().extend(paths.iter().cloned());
            }
            // Stays in the Dock or the tray when its window closes, so opening it again is instant.
            #[cfg(any(target_os = "macos", feature = "tray"))]
            tauri::WindowEvent::CloseRequested { api, .. } => {
                api.prevent_close();
                let _ = window.hide();
            }
            _ => {}
        })
        .build(tauri::generate_context!())
        .expect("Notegram could not start")
        .run(|_app, _event| {
            #[cfg(target_os = "macos")]
            if let tauri::RunEvent::Reopen { .. } = _event {
                show(_app);
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_from_the_server_stay_in_the_folder() {
        assert_eq!(safe_name("../../.zshrc"), "_.._.zshrc");
        assert_eq!(safe_name(r"C:\x.exe"), "C__x.exe");
        assert_eq!(safe_name(".."), "file");
        assert_eq!(safe_name("Faktúra 1.pdf"), "Faktúra 1.pdf");
        assert!(free_path(Path::new("/nowhere"), "a/b").starts_with("/nowhere"));
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn login_item_is_a_valid_plist() {
        let file = std::env::temp_dir().join(format!("notegram-{}.plist", std::process::id()));
        std::fs::write(&file, login_item("/Applications/A & <B>.app/Contents/MacOS/notegram")).unwrap();
        let out = std::process::Command::new("plutil")
            .args(["-extract", "ProgramArguments.0", "raw"])
            .arg(&file)
            .output()
            .unwrap();
        std::fs::remove_file(&file).unwrap();
        assert_eq!(String::from_utf8_lossy(&out.stdout).trim(), "/Applications/A & <B>.app/Contents/MacOS/notegram");
    }
}
