// index.html tek kaynaktır; uygulama derlenirken dist/ klasörüne kopyalanır.
// Menüdeki sürüm yazısı derlenen sürümle doldurulur (SURUM ortam değişkeni, yoksa tauri.conf.json).
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = new URL('../', import.meta.url);
const path = name => fileURLToPath(new URL(name, root));
const version = process.env.SURUM || JSON.parse(readFileSync(path('src-tauri/tauri.conf.json'), 'utf8')).version;
mkdirSync(path('dist/assets/'), { recursive: true });
writeFileSync(path('dist/index.html'), readFileSync(path('index.html'), 'utf8').replace(/(<button id="version"[^>]*>Sürüm )[^<]*/, (_, start) => start + version));
for (const file of ['egg.jpg', 'icon.svg']) copyFileSync(path('assets/' + file), path('dist/assets/' + file));
