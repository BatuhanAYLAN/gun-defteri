# Gün Defteri

Görev listesi, saatlik günlük plan ve takvim. Veriler cihazda durur (uygulamada ayrıca diskte `yedek.json` olarak); istersen kendi sunucunla cihazlar arasında eşitlenir.

## Kullanım

- **Tarayıcıda:** `index.html` dosyasını aç. Kurulum gerekmez.
- **Windows, Linux, Android:** GitHub'da *Actions → Yayınla → Run workflow* çalıştır, çıkan dosyaları indir.

Windows ve Linux uygulamasında pencereyi kapatmak uygulamayı sistem tepsisine alır. Tamamen kapatmak için tepsi simgesinden *Çıkış*.

## Güncelleme

Windows ve Linux (AppImage) uygulaması yeni sürümü kendisi bulur: *Güncelleme geldi · Yükle*. Android güncellemesi Play Store'dan gelir.

Bunun için depo herkese açık olmalı ve *Settings → Secrets → Actions* altında `TAURI_SIGNING_PRIVATE_KEY` ile `TAURI_SIGNING_PRIVATE_KEY_PASSWORD` bulunmalı.

## Geliştirme

Gerekenler: Node 24, Rust (stable). Linux'ta ayrıca `webkit2gtk-4.1`, `librsvg` ve `libayatana-appindicator`.

```sh
npm install
npm test                          # arayüz testleri
(cd server && cargo test)         # sunucu testleri
npx tauri icon assets/icon.svg    # ilk derlemeden önce bir kez
npx tauri dev                     # uygulamayı çalıştır
npx tauri build                   # kurulum paketleri
```

Arch tabanlı sistemlerde AppImage derlemesi hata verirse: `NO_STRIP=true npx tauri build`.

## Eşitleme sunucusu

Cloudflare Worker (`server/`). *Yayınla* akışı sunucuyu da kurar. Depoda iki gizli değer gerekir:

| Ad | Değer |
|---|---|
| `CLOUDFLARE_API_TOKEN` | Worker yayınlama yetkili Cloudflare anahtarı |
| `SYNC_KEY` | Eşitleme şifresi: en az 12 karakter, boşluk ve Türkçe harf yok |

Başka bir Cloudflare hesabı için `.github/workflows/yayinla.yml` içindeki `CLOUDFLARE_ACCOUNT_ID` değerini değiştir.

Sonra uygulamada *Eşitleme* düğmesine sunucu adresini ve şifreyi gir.

## Bilinmesi gerekenler

- Notlar sunucuda şifrelenmeden saklanır.
- Eşitlenen veri sınırı yaklaşık 1,9 MB.
- Bilgisayardan eklenen planın hatırlatması telefona arka planda ulaşır; Android bunu en sık 15 dakikada bir yapar, uyku modunda daha geç.
- Android APK hata ayıklama sürümüdür. Yeni sürüm için eskisini kaldırman gerekebilir; kaldırmadan önce eşitlemenin açık olduğundan emin ol.
