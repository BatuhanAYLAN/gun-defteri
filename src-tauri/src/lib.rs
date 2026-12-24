use std::{fs, io::ErrorKind, path::PathBuf};
use tauri::{AppHandle, Manager};

fn backup_path(app: &AppHandle) -> Result<PathBuf, String> {
    let dir = app.path().app_data_dir().map_err(|e| e.to_string())?;
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    Ok(dir.join("yedek.json"))
}

#[tauri::command]
fn read_backup(app: AppHandle) -> Result<Option<String>, String> {
    match fs::read_to_string(backup_path(&app)?) {
        Ok(text) => Ok(Some(text)),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e.to_string()),
    }
}

#[tauri::command]
fn write_backup(app: AppHandle, data: String) -> Result<(), String> {
    let path = backup_path(&app)?;
    let temp = path.with_extension("tmp");
    // Önce diske tam yazılır, sonra adı değişir: yarım dosya asıl yedeğin yerine geçmez.
    fs::File::create(&temp)
        .and_then(|mut file| {
            std::io::Write::write_all(&mut file, data.as_bytes())?;
            file.sync_all()
        })
        .and_then(|()| fs::rename(&temp, &path))
        .map_err(|e| e.to_string())
}

/// Menüde gösterilen uygulama sürümü.
#[tauri::command]
fn app_version(app: AppHandle) -> String {
    app.package_info().version.to_string()
}

/// Telefondaki hatırlatma alarmları için dakika listesi (örn. "[30,15]"); yedek.json'un yanına yazılır.
#[tauri::command]
fn set_reminders(app: AppHandle, leads: String) -> Result<(), String> {
    let path = backup_path(&app)?.with_file_name("hatirlatma.json");
    fs::write(path, leads).map_err(|e| e.to_string())
}

/// Android widget'ların okuduğu yardımcı dosyalar (uygulamanın renkleri, eşitleme ayarı ve son ortak hal); yedek.json'un yanına yazılır.
#[tauri::command]
fn write_aux(app: AppHandle, name: String, data: String) -> Result<(), String> {
    if !matches!(name.as_str(), "tema.json" | "esitleme.json" | "ortak.json") {
        return Err("geçersiz dosya adı".into());
    }
    fs::write(backup_path(&app)?.with_file_name(name), data).map_err(|e| e.to_string())
}

/// Widget'ta işaretlenen görevleri bir kez döndürür ve dosyayı siler.
#[tauri::command]
fn take_widget_actions(app: AppHandle) -> Result<Option<String>, String> {
    let path = backup_path(&app)?.with_file_name("widget-islemler.json");
    match fs::read_to_string(&path) {
        Ok(text) => {
            let _ = fs::remove_file(&path);
            Ok(Some(text))
        }
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e.to_string()),
    }
}

#[cfg(desktop)]
fn show(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

/// Pencere kapatılınca uygulama sistem tepsisinde kalır; çıkış tepsi menüsünden yapılır.
#[cfg(desktop)]
fn with_tray(builder: tauri::Builder<tauri::Wry>) -> tauri::Builder<tauri::Wry> {
    use tauri::menu::{Menu, MenuItem};
    use tauri::tray::{MouseButton, TrayIconBuilder, TrayIconEvent};

    builder
        // Gizliyken yeniden başlatılırsa ikinci kopya açılmaz, var olan pencere gelir.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| show(app)))
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_autostart::init(tauri_plugin_autostart::MacosLauncher::LaunchAgent, None))
        .setup(|app| {
            // shortcut: açılışta başlatma hep açık, menüde kapatma düğmesi yok; istenirse disable() bir düğmeye bağlanır.
            use tauri_plugin_autostart::ManagerExt;
            let _ = app.autolaunch().enable();
            let open = MenuItem::with_id(app, "open", "Aç", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "Çıkış", true, None::<&str>)?;
            let mut tray = TrayIconBuilder::new()
                .tooltip("Gün Defteri")
                .menu(&Menu::with_items(app, &[&open, &quit])?)
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "open" => show(app),
                    "quit" => app.exit(0),
                    _ => {}
                })
                // Linux tepsisi tıklama bildirmez; orada menü kullanılır.
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click { button: MouseButton::Left, .. } = event {
                        show(tray.app_handle());
                    }
                });
            if let Some(icon) = app.default_window_icon() {
                tray = tray.icon(icon.clone());
            }
            tray.build(app)?;
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let _ = window.hide();
            }
        })
}

/// Yeni sürüm varsa numarasını döndürür. Android güncellemesi Play Store'dan gelir.
#[tauri::command]
async fn check_update(app: AppHandle) -> Result<Option<String>, String> {
    #[cfg(desktop)]
    {
        use tauri_plugin_updater::UpdaterExt;
        let updater = app.updater().map_err(|e| e.to_string())?;
        let update = updater.check().await.map_err(|e| e.to_string())?;
        Ok(update.map(|update| update.version))
    }
    #[cfg(mobile)]
    {
        let _ = app;
        Ok(None)
    }
}

/// İmzası doğrulanan güncellemeyi kurar ve uygulamayı yeniden başlatır.
#[tauri::command]
async fn install_update(app: AppHandle) -> Result<(), String> {
    #[cfg(desktop)]
    {
        use tauri_plugin_updater::UpdaterExt;
        let updater = app.updater().map_err(|e| e.to_string())?;
        if let Some(update) = updater.check().await.map_err(|e| e.to_string())? {
            update.download_and_install(|_, _| {}, || {}).await.map_err(|e| e.to_string())?;
            app.restart();
        }
    }
    #[cfg(mobile)]
    let _ = app;
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default().plugin(tauri_plugin_notification::init());
    #[cfg(desktop)]
    let builder = with_tray(builder);
    builder
        .invoke_handler(tauri::generate_handler![read_backup, write_backup, app_version, set_reminders, write_aux, take_widget_actions, check_update, install_update])
        .run(tauri::generate_context!())
        .expect("Gün Defteri başlatılamadı");
}
