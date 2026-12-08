// index.html tek kaynaktır; uygulama derlenirken dist/ klasörüne kopyalanır.
import { copyFileSync, mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = new URL('../', import.meta.url);
mkdirSync(fileURLToPath(new URL('dist/', root)), { recursive: true });
copyFileSync(fileURLToPath(new URL('index.html', root)), fileURLToPath(new URL('dist/index.html', root)));
