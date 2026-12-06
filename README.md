<div align="center">

<img src="docs/logo.svg" width="120" alt="Logo Pilah" />

# Pilah

**Galeri penuh? Swipe aja.**

Galeri sekaligus pembersih foto dan video untuk Android.
Pilah cepat dengan satu tangan, tinjau dulu, baru hapus permanen.

![Android](https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4?logo=jetpackcompose&logoColor=white)
![Versi](https://img.shields.io/badge/versi-2.0-0F766E)
![Lisensi](https://img.shields.io/badge/lisensi-MIT-blue)

</div>

---

## Apa ini?

Pilah (dulu bernama SwipeBersih) membantu kamu merapikan galeri tanpa pusing.
Geser **kiri** untuk menandai **Erase**, geser **kanan** untuk **Keep**.
Tanda hanya mencatat lokasi file. **Tidak ada yang terhapus** sampai kamu
mengonfirmasinya di tab Erase.

Sejak versi 2.0, Pilah juga berfungsi sebagai galeri lengkap:
lihat semua foto dan video, jelajahi album, salin atau pindah file.

## Fitur

### Memilah dengan swipe

| | |
|---|---|
| 👆 **Swipe atau tombol** | Kiri = Erase, kanan = Keep, tengah = Undo |
| 🤚 **Nyaman satu tangan** | Tombol berdekatan, bisa dipindah ke kiri atau kanan |
| 🗂️ **Pilih kelompok** | Per bulan, minggu, atau folder |
| 📊 **Urutkan** | Berdasarkan tanggal atau ukuran file |
| ⏭️ **Lewati yang sudah ditandai** | Fokus ke media yang belum dipilah |
| ℹ️ **Info lengkap** | Tanggal, ukuran, resolusi, perangkat, durasi, fps |

### Galeri

| | |
|---|---|
| 🎞️ **Tab Video, Foto, Album, Erase** | Semua media rapi di satu tempat |
| 🔍 **Cubit untuk zoom grid** | Dari 1 sampai 40 kolom |
| 📅 **Pembatas hari** | Mudah mencari berdasarkan tanggal |
| 📁 **Album** | Lihat isi folder, urutkan, salin atau pindah file |
| 🙈 **Otomatis tersembunyi** | Media bertanda Erase tidak muncul di galeri |

### Penampil layar penuh

| | |
|---|---|
| 🖼️ **Foto utuh** | Tidak terpotong, bisa dicubit sampai 6x dan diputar |
| 🎬 **Video** | Autoplay, slider, play/pause, mute, kecepatan putar |
| 🔁 **Ulang** | Ulang satu video, satu folder, atau matikan |
| 📱 **Mode landscape** | HP tetap tegak, UI hilang otomatis |
| 📤 **Aksi cepat** | Bagikan, salin, pindah, info, erase, undo |

## Cara kerja yang aman

```mermaid
flowchart LR
    A[Swipe kiri<br/>tandai Erase] --> B[Masuk tab Erase<br/>file masih di tempat asal]
    B --> C{Tinjau ulang}
    C -->|Salah tandai| D[Restore]
    C -->|Yakin| E[Hapus permanen<br/>konfirmasi sistem Android]
```

- Menandai **tidak mengubah atau memindahkan** file.
- Tanda tersimpan walau aplikasi ditutup.
- Penghapusan memakai dialog konfirmasi resmi Android, maksimal 500 file per konfirmasi.

> ⚠️ File yang dihapus permanen **tidak bisa dikembalikan**.

## Cara pakai

1. Buka aplikasi dan izinkan akses foto dan video.
2. Pilih tab **Foto**, **Video**, atau **Album**.
3. Tekan tombol **Swipe** untuk mulai memilah.
4. Buka tab **Erase**, periksa ulang, lalu hapus permanen.

## Pasang aplikasi

**Lewat GitHub Actions** (tanpa Android Studio)

1. Buka tab **Actions** di repositori ini.
2. Pilih workflow **Build APK**, lalu **Run workflow**.
3. Setelah selesai, unduh artefak `Pilah-apk`.
4. Pasang `app-debug.apk` di HP. Izinkan pemasangan dari sumber lain bila diminta.

**Build sendiri**

```bash
git clone <url-repositori-ini>
cd <folder-repositori>
gradle assembleDebug
```

Hasilnya ada di `app/build/outputs/apk/debug/app-debug.apk`.
Bisa juga lewat Android Studio: **Build > Build APK**.

| Kebutuhan | Versi |
|---|---|
| Android | 11 atau lebih baru (minSdk 30) |
| JDK | 17 |
| Gradle | 8.9 |
| Android Gradle Plugin | 8.7.3 |

## Privasi dan izin

Aplikasi tidak meminta izin internet. Semua proses terjadi di perangkatmu.

| Izin | Untuk apa |
|---|---|
| `READ_MEDIA_IMAGES` | Membaca foto |
| `READ_MEDIA_VIDEO` | Membaca video |
| `READ_MEDIA_VISUAL_USER_SELECTED` | Akses sebagian media (Android 14+) |
| `READ_EXTERNAL_STORAGE` | Membaca media di Android 12 ke bawah |

## Teknologi

Kotlin, Jetpack Compose, Material 3, Media3 ExoPlayer 1.5.1, Coil 2.7.0, ExifInterface.

<details>
<summary><b>Struktur kode</b></summary>

Folder `app/src/main/java/com/swipebersih/app/`

| File | Isi |
|---|---|
| `MainActivity.kt` | Izin media, setup Coil |
| `App.kt` | Navigasi tab, state bersama, hapus permanen, salin dan pindah |
| `Data.kt` | Query MediaStore, grouping, urutan, penyimpanan tanda |
| `Gallery.kt` | Grid galeri, daftar dan isi album |
| `Thumb.kt` | Thumbnail kecil dan cache memori |
| `Swipe.kt` | Mode swipe Keep/Erase |
| `Viewer.kt` | Zoom dan video untuk mode swipe |
| `FullViewer.kt` | Penampil layar penuh |
| `TrashScreen.kt` | Panel Erase, restore, konfirmasi |
| `FileOps.kt` | Salin, pindah, bagikan |
| `Info.kt` | Info media (EXIF, resolusi, durasi) |

</details>

## Status

Versi 2.0 aktif dikembangkan dan masih diuji. Yang belum diuji menyeluruh:
kinerja dengan ribuan media, hapus lebih dari 500 file sekaligus, dan akses
sebagian media di Android 14+. Gunakan **file salinan** saat mencoba hapus permanen.

## Lapor bug

Buat [Issue](../../issues) dan sertakan:

- Tipe HP dan versi Android
- Langkah sampai bug muncul
- Yang diharapkan dan yang terjadi
- Pesan error atau log, bila ada

## Lisensi

[MIT](LICENSE) © 2026 Naufan.Imd
