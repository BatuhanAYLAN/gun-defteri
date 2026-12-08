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

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![read_backup, write_backup])
        .run(tauri::generate_context!())
        .expect("Gün Defteri başlatılamadı");
}
