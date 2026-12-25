# HyperFloat — Xiaomi HyperOS 2.0 Floating Window for Android

Replika 1:1 **Xiaomi HyperOS 2.0 Floating Window** untuk Android (Kotlin + Jetpack Compose + AndroidX SpringAnimation + Shizuku VirtualDisplay).

## Fitur Utama

- **Gestur HyperOS 2.0 Lengkap**
  - **Kapsul 3 Titik Atas (`• • •`)**: Ketuk untuk membuka menu kapsul kaca (*Back*, *Split Atas*, *Split Bawah*, *Layar Penuh*, *Mini Window*, *Tutup*). Seret ke pojok kiri/kanan atas untuk *snap* ke **Mini Window** lengkap dengan *ghost preview*.
  - **Pill Bawah**: Tarik ke **bawah** untuk **Layar Penuh** (*fullscreen outline preview*), tarik ke **atas** untuk **Tutup**.
  - **Garis Lengkung Resize Sudut Bawah**: Tarik sudut lengkung kiri/kanan bawah untuk ubah ukuran bebas; perkecil melewati batas untuk otomatis masuk **Mini Window**.
  - **Mini Window & Side-Edge Dock**: Lempar (*flick*) dengan fisika *velocity spring* ke 4 sudut layar, ketuk 1× untuk kembali normal, ketuk 2× untuk layar penuh, dorong ke tepi layar untuk disembunyikan sebagai tab tepi, atau tarik ke lingkaran `✕` untuk menutup.
- **Smart Sidebar (Bilah Sisi Pintar)**
  - Bilah tipis di tepi kiri/kanan (tahan lama untuk geser vertikal, geser masuk untuk membuka panel frosted blur `FLAG_BLUR_BEHIND` Android 12+).
- **Multi-Floating Window (Hingga 2 Jendela Bersamaan)**
  - Mendukung 2 jendela mengambang aktif bersamaan ala HyperOS 2.0 dengan fokus Z-order dan pencegahan tabrakan sudut Mini Window.
- **Dual Execution Engine**
  - **Shizuku VirtualDisplay**: Jalankan aplikasi pihak ketiga apa pun (WhatsApp, YouTube, Instagram, dll.) langsung di dalam jendela HyperOS melalui `VirtualDisplay` + `TextureView` + injeksi sentuhan & Back key.
  - **Mode Instan Tanpa Shizuku**: Dilengkapi applet bawaan (**Hyper Browser**, **Hyper Notes**, **Kalkulator HyperOS**) + fallback **Android Native Freeform**.

## Cara Build

```bash
./gradlew assembleDebug
```

APK debug akan dihasilkan di `app/build/outputs/apk/debug/app-debug.apk`.
Setiap push ke branch `main` juga otomatis mem-build APK melalui **GitHub Actions** (bisa diunduh langsung dari tab **Actions → Build Android Debug APK → Artifacts**).

## Setup di HP Android

1. Install APK di perangkat Android 10+ (API 29+).
2. Buka **HyperFloat** dan izinkan **Tampil di Atas Aplikasi (Overlay)**.
3. *(Opsional untuk semua aplikasi pihak ketiga)*: Jalankan [Shizuku](https://shizuku.rikka.app/) lalu ketuk **Hubungkan** pada baris *Shizuku VirtualDisplay* di dalam HyperFloat.
4. *(Opsional untuk Split Screen)*: Aktifkan layanan aksesibilitas **HyperFloat Split & Navigation Helper**.
