<div align="center">

<img src="src-tauri/icons/128x128@2x.png" width="112" alt="TKPlay logosu">

# TKPlay

**Windows ve Android için müzik ve video oynatıcı, indirici ve gömülü tarayıcı: Ciel Sürümü.**

[![Son sürüm](https://img.shields.io/github/v/release/TKaanYT/TKPlay?label=indir&color=22d3ee)](https://github.com/TKaanYT/TKPlay/releases/latest)

[English](README.md)

![Oynatıcı](screenshots/tr/player.png)

</div>

## Windows İçin İndirme

Telefon için [Android Uygulaması](#android-uygulaması) bölümüne bak.

1. [Son sürümü](https://github.com/TKaanYT/TKPlay/releases/latest) aç.
2. `TKPlay_X.Y.Z_x64-setup.exe` dosyasını indir ve çalıştır.
3. FFmpeg'i bir kez kur. TKPlay ses ve video dönüştürmek için ona ihtiyaç duyar:

```powershell
winget install Gyan.FFmpeg
```

> Kurulum dosyası imzalı olmadığı için Windows SmartScreen uyarı verebilir. **Ek bilgi → Yine de çalıştır**'a bas.

Uygulama Türkçe ve İngilizce. Windows dilini kullanır; **Ayarlar & Temalar → Arka Plan & Görünüm** bölümünden değiştirebilirsin.

## Özellikler

- **İndirici:** Ara ya da bağlantı yapıştır; ses veya video, kalite, en-boy oranı ve altyazı seç. İndirmeler duraklatılıp sürdürülebilen bir sırada ilerler.
- **Spotify, Deezer, Apple Music ve Tidal listeleri:** Herkese açık bir liste, albüm, sanatçı ya da şarkı bağlantısı yapıştır. Bu siteler seslerini kilitler; TKPlay şarkı adlarını okur, her şarkıyı YouTube'da bulur ve oradan indirir. YouTube'da olmayan şarkılar uyarı ve kopyalama düğmesiyle listelenir.
- **Oynatıcı:** Yerel klasörler, karma listeler ve çevrimiçi dinleme tek yerde; eş zamanlı şarkı sözü, kapak görseli, karıştırma ve tekrar.
- **Gömülü tarayıcı:** Sekmeler, gizli sekme, reklam engelleme, kendi betiklerin ve sayfadaki medyayı tek tıkla yakalama.
- **Müzik Bul:** Şarkıyı mikrofondan ya da bilgisayarda çalan sesten tanır.
- **Telif Kontrolü:** Dosya bırak veya video bağlantısı yapıştır. Müziği tanır, videoda kullanmanın riskini tahmin eder. Bu bir tahmindir, hukuki görüş değildir.
- **Ses Stüdyosu:** Ses kaydındaki dip gürültüsünü internetsiz temizler; ses değiştirici, ton, 7 bantlı ekolayzer, önce/sonra dinleme. WAV, MP3, FLAC veya M4A kaydeder.
- **Otomatik güncelleme:** Yeni sürümler buradan, GitHub'dan bulunup arka planda indirilir. Ne zaman kurulacağını sen seçersin; müziklerin ve ayarların kalır.
- **56 tema:** Tensura, neon, doğa ve AMOLED görünümler ya da kendi arka planın.
- **Sessiz arka plan:** Küçültülmüşken, tepsideyken ya da başka pencerelerin altındayken çizimi durdurur, ses çalmayan sekmeleri uyutur. Müzik çalmaya devam eder.

## Ekran Görüntüleri

| Ses Stüdyosu | İndirici |
|---|---|
| ![Ses Stüdyosu](screenshots/tr/studio.png) | ![İndirici](screenshots/tr/downloader.png) |

| Telif Kontrolü | Temalar |
|---|---|
| ![Telif Kontrolü](screenshots/tr/copyright.png) | ![Temalar](screenshots/tr/themes.png) |

## Android Uygulaması

TKPlay, Android 10 ve üstü telefon ve tabletlerde de çalışır.

1. Telefonunda [son sürümü](https://github.com/TKaanYT/TKPlay/releases/latest) aç.
2. `TKPlay_X.Y.Z_android.apk` dosyasını indir. Telefonun kuramadığını söylerse `_android_32bit.apk` dosyasını al.
3. Dosyaya dokun ve bu kaynaktan yüklemeye izin ver. Uygulama Google Play'den gelmediği için Play Protect uyarı verebilir.

- Ses Stüdyosu dışında bilgisayardaki özellikler: arama ve çevrimiçi dinleme, indirme, şarkı listeleri, sekmeli tarayıcı, Müzik Bul, Telif Kontrolü ve temalar.
- 10 bantlı ekolayzer ve bilgisayardaki TKPlay'e kumanda.
- Çalan şarkı bildirimlerde ve kilit ekranında görünür. Bir şey çalmıyorken başka uygulamaya geçince TKPlay pil harcamamak için kendini kapatır.

Kodu GPL-3.0 lisansıyla [`mobile/`](mobile/) klasöründedir.

## Kaynaktan Derleme

[Node.js](https://nodejs.org) ve [Rust](https://rustup.rs) gerekir. `stable-x86_64-pc-windows-gnu` ile derlenip denenmiştir.

```powershell
npm install
npx tauri build --bundles nsis
```

Klasör yolunda Türkçe karakter varsa önce `CARGO_TARGET_DIR` değişkenini sade bir yola ayarla, örneğin `C:\tkplay-target`.

Testler:

```powershell
cd src-tauri
cargo test --release --lib
```

## Notlar

- Yalnızca hakkına sahip olduğun içerikleri indir ve kullan. Yasalara ve sitelerin kurallarına uymak senin sorumluluğundadır.
- TKPlay hayran yapımı bir projedir. Tensura'nın yapımcılarıyla, YouTube, Shazam veya burada adı geçen başka bir hizmetle bağlantısı yoktur.
- Kullanılan projeler: [Tauri](https://tauri.app), [React](https://react.dev), [yt-dlp](https://github.com/yt-dlp/yt-dlp), [FFmpeg](https://ffmpeg.org), [DeepFilterNet](https://github.com/Rikorose/DeepFilterNet), [LRCLIB](https://lrclib.net).
