// `tauri android init` sonrası çalışır: widget'ları, hatırlatma alarmlarını ve izinleri
// üretilen Android projesine ekler. Kaynaklar android/ klasöründedir.
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const read = path => readFileSync(join(root, path), 'utf8');
const conf = path => existsSync(join(root, path)) ? JSON.parse(read(path)) : {};
const pkg = conf('src-tauri/tauri.android.conf.json').identifier ?? conf('src-tauri/tauri.conf.json').identifier;
const main = join(root, 'src-tauri/gen/android/app/src/main');
if (!existsSync(main)) throw Error('Önce `tauri android init` çalıştırılmalı: ' + main);

// Paket adındaki "-" Kotlin'de "_" olur (Tauri de böyle yapar).
const kotlinPkg = pkg.replaceAll('-', '_');
const javaDir = join(main, 'java', ...kotlinPkg.split('.'));
mkdirSync(javaDir, { recursive: true });
for (const file of readdirSync(join(root, 'android/kotlin'))) {
  writeFileSync(join(javaDir, file), read('android/kotlin/' + file).replaceAll('__PKG__', kotlinPkg));
}
cpSync(join(root, 'android/res'), join(main, 'res'), { recursive: true });

const manifestPath = join(main, 'AndroidManifest.xml');
let manifest = readFileSync(manifestPath, 'utf8');
if (!manifest.includes('.TasksWidget')) {
  manifest = manifest.replace(/(\s*<application)/, '\n' + read('android/manifest-izinler.xml').trimEnd() + '$1');
  manifest = manifest.replace(/(\s*<\/application>)/, '\n' + read('android/manifest-bilesenler.xml').trimEnd() + '$1');
  writeFileSync(manifestPath, manifest);
}

// Uygulamadan çıkınca (kayıt diske yazıldıktan sonra) widget'lar ve alarmlar yenilenir.
const activityPath = join(javaDir, 'MainActivity.kt');
let activity = readFileSync(activityPath, 'utf8');
if (!activity.includes('GunAndroid')) {
  const hooks = `
  override fun onResume() {
    super.onResume()
    GunAndroid.channel(this)
    GunAndroid.askExactAlarm(this)
  }

  override fun onPause() {
    super.onPause()
    val context = applicationContext
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ GunAndroid.refresh(context) }, 2000)
  }
}
`;
  activity = activity.replace(/}\s*$/, hooks);
  writeFileSync(activityPath, activity);
}
console.log('Android eklemeleri tamam:', kotlinPkg);
