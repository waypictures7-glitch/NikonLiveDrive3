# NikonLive Drive — Live Nikon OTG Tethering to Google Drive & QR Gallery

Aplikasi Android ringan & cepat untuk fotografer Nikon (DSLR lama seperti D40/D90/D750 hingga Mirrorless terbaru Z5/Z6 III/Z8/Z9) yang terinspirasi dari alur kerja **Piufoto**, **EventPixel**, dan **GuestCam**.

## Fitur Utama
1. **Deteksi Otomatis Kamera Nikon (USB OTG PTP/MTP)**: Membaca seri kamera Nikon lama hingga terbaru secara otomatis.
2. **Auto-Transfer Saat Shutter Ditekan**: Foto JPEG langsung masuk ke HP begitu tombol shutter kamera ditekan.
3. **Editing Cepat Real-Time**: Crop (Bebas, 1:1, 4:5, 3:2, 16:9), Kemiringan/Straighten (-45° s/d +45° + Rotate 90°), dan Pewarnaan Standar (Exposure, Kontras, Highlight, Shadow, Saturasi, Suhu WB, Tint).
4. **Simpan & Auto-Terapkan Preset**: Simpan riwayat editing ke preset lokal dan aktifkan toggle **Auto** agar foto baru otomatis terlihat estetik.
5. **Kirim ke Google Drive (Latar Belakang)**: Upload berjalan via Android WorkManager sehingga Anda bisa langsung mengedit foto berikutnya tanpa menunggu. Dilengkapi pengaturan **Ubah Nama**, **Watermark Teks**, **Kompresi & Resize ala Lightroom Mobile**, serta notifikasi ringkas saat foto masuk.
6. **Kartu QR Tamu (Instant Sharing)**: Tampilkan atau bagikan QR Code link folder Google Drive agar tamu langsung scan dan melihat foto.

## Cara Build `.apk` Otomatis di GitHub (Tanpa Android Studio)
1. Buat repository baru di [GitHub](https://github.com/new) (misalnya `NikonLiveDrive`).
2. Ekstrak file ZIP ini, lalu upload seluruh isi folder `NikonLiveDrive` ke repository GitHub Anda (pastikan folder `.github/workflows/build-apk.yml` ikut ter-upload).
3. Buka tab **Actions** di repository GitHub Anda.
4. Workflow **Build NikonLive Drive APK** akan berjalan otomatis (atau klik **Run workflow**).
5. Tunggu sekitar 2–4 menit hingga status berubah hijau (✓).
6. Klik hasil run tersebut, gulir ke bagian **Artifacts**, lalu unduh **NikonLiveDrive-APK** (di dalamnya terdapat `NikonLiveDrive-debug.apk`).
7. Instal APK di HP Android Anda (aktifkan *Install from unknown sources*).

## Setup Login Google Drive (OAuth Android)
Agar tombol **Login Akun Google Drive** berfungsi:
1. Buka [Google Cloud Console](https://console.cloud.google.com/), buat project baru, dan aktifkan **Google Drive API**.
2. Masuk ke **APIs & Services → OAuth consent screen**, pilih *External*, tambahkan email Anda di *Test users*.
3. Masuk ke **Credentials → Create Credentials → OAuth client ID → Android**.
4. Masukkan Package Name: `com.nikonlive.drive` dan SHA-1 debug keystore Anda.
