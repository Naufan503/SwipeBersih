<div align="center">

<img src="docs/logo.svg" width="120" alt="Logo Pilah" />

# Pilah

**Galeri penuh? Swipe aja.**

Galeri sekaligus pembersih foto dan video untuk Android.
Pilah cepat dengan satu tangan, tinjau dulu, baru hapus permanen.

![Android](https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4?logo=jetpackcompose&logoColor=white)
![Lisensi](https://img.shields.io/badge/lisensi-MIT-blue)

</div>

---

## Daftar isi

- [Apa ini?](#apa-ini)
- [Cara kerja yang aman](#cara-kerja-yang-aman)
- [Fitur](#fitur)
  - [Layar utama](#layar-utama)
  - [Mode Swipe](#mode-swipe-keep--erase)
  - [Mode Select](#mode-select-pilih-banyak)
  - [Penampil layar penuh](#penampil-layar-penuh)
  - [Video](#video)
  - [Album, salin, dan pindah](#album-salin-dan-pindah)
  - [Favorit](#favorit)
  - [Panel Erase](#panel-erase)
- [Cara pakai](#cara-pakai)
- [Pasang aplikasi](#pasang-aplikasi)
- [Privasi dan izin](#privasi-dan-izin)
- [Teknologi dan struktur kode](#teknologi)
- [Status, bug, lisensi](#status)

---

## Apa ini?

Pilah (dulu bernama SwipeBersih) membantu kamu merapikan galeri tanpa pusing.
Geser **kiri** untuk menandai **Erase**, geser **kanan** untuk **Keep**.
Tanda hanya mencatat lokasi file. **Tidak ada yang terhapus** sampai kamu
mengonfirmasinya sendiri di tab Erase.

Selain pembersih, Pilah juga galeri lengkap: lihat semua foto dan video,
jelajahi album, tandai favorit, salin atau pindah file, dan putar video dengan
kontrol yang lengkap.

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
- Media bertanda Erase otomatis **disembunyikan dari galeri**, jadi tidak ikut terlihat saat kamu menjelajah.
- Penghapusan memakai dialog konfirmasi resmi Android, maksimal 500 file per konfirmasi. Lebih dari itu dikirim bertahap.

> ⚠️ File yang dihapus permanen **tidak bisa dikembalikan**.

---

## Fitur

### Layar utama

Bar bawah berisi lima tombol: **Video**, **Foto**, **Favorit**, **Album**, **Erase**.

Tombol **Video** dan **Foto** juga menjadi filter untuk **Favorit**, **Album**, dan **Erase**. Di tab itu tiap tombol berfungsi sebagai saklar: menyala = jenis itu ditampilkan, keduanya menyala = semua. Ketuk **dua kali cepat** pada salah satu tombol untuk membuka **Foto & Video** dengan filter itu (kalau jenis yang diketuk sudah ada di filter sebelumnya, filternya dipertahankan; kalau belum, hanya jenis itu). "Salin semua" dan "Pindah semua" di Favorit mengikuti isi yang tampil.

**Foto dan Video berbagi satu tampilan.** Secara default keduanya menyala bersama
dengan satu latar bulat yang menyatu, dan galeri menampilkan **semua foto dan video**
urut tanggal terbaru.

| Kamu ketuk | Hasilnya |
|---|---|
| **Foto** (saat tampilan semua) | Hanya foto. Latar bulat pindah ke tombol Foto |
| **Video** (saat tampilan semua) | Hanya video. Latar bulat pindah ke tombol Video |
| **Foto** saat sudah di tampilan foto | Kembali ke tampilan semua |
| **Video** saat sudah di tampilan video | Kembali ke tampilan semua |
| **Foto** saat di tampilan video | Pindah ke foto saja |
| **Foto** atau **Video** dari tab lain | Masuk ke tampilan foto saja atau video saja |

Judul layar, isi penampil, dan tombol Swipe selalu mengikuti tampilan yang aktif.

**Grid galeri**

| | |
|---|---|
| 🔍 **Cubit untuk zoom grid** | Dari 1 sampai 60 kolom. Di 1 kolom, foto tampil utuh sesuai rasio aslinya |
| 🎯 **Buka media di 7 kolom atau kurang** | Di 8 kolom ke atas tile hanya digambar sebagai siluet (supaya ringan) dan tidak bisa dibuka. Grid di sana digambar dalam satu Canvas dari thumbnail mini yang tersimpan di perangkat (lihat bagian *Thumbnail mini*), tanpa border dan tanpa kotak kosong per tile (celahnya transparan). Ketuk tile di sana memunculkan kedipan border biru di tepi grid dan pesan kecil di bawah. Cubit sampai 7 kolom atau kurang, border berkedip lagi sebagai tanda tile sudah bisa dibuka |
| 🔍 **Ketuk di grid rapat** | Sampai 6 kolom dipakai grid biasa. Di 7-12 kolom (grid rapat) ketuk foto langsung membukanya. Di 13 kolom ke atas, ketuk satu foto memunculkan kaca pembesar di tengah foto itu berisi foto sekitarnya dengan urutan grid utuh (4x4 di 13 kolom, naik sampai 7x7 di 60 kolom), foto lain meredup. Ketuk foto yang dituju untuk membukanya, atau sentuh kaca lalu geser jempol (border foto yang akan terpilih mengikuti) dan lepas. Ketuk di luar kaca atau tekan Back untuk menutup. Saat kembali dari viewer, grid masih di jumlah kolom yang sama |
| 📍 **Penanda foto terakhir dilihat** | Saat kembali dari viewer: sampai 12 kolom, border foto terakhir yang dilihat berkedip. Di atas 12 kolom muncul huruf X besar dengan pusat di foto itu (foto diberi blok putih), diam 0,1 detik, lalu mengecil diikuti lingkaran yang berakhir di foto. Jika fotonya di luar layar, grid menggulir dulu ke sana. Penanda hanya diputar sekali setelah kembali dari viewer; sentuhan apa pun atau mengubah jumlah kolom menghentikannya |
| ✋ **Select di grid rapat** | Ketuk tombol **Select** di atas, lalu satu ketukan = pilih. Tahan tile untuk masuk mode select hanya berlaku di 7 kolom atau kurang (di grid rapat, tahan dipakai untuk zoom otomatis) |
| 📅 **Pembatas hari** | Tiap hari diberi judul, misalnya "Minggu • 6 Des 2026". Di Foto/Video bisa dimatikan lewat menu ⋮ di pojok kanan atas supaya semua media rapat tanpa judul. Pilihan diingat |
| 🧷 **Posisi scroll diingat** | Buka foto di tengah galeri, lalu kembali: kamu tetap di tempat yang sama. Berlaku juga setelah keluar dari mode Swipe, dan untuk tiap tab dan tiap album |
| 🎚️ **Slider cepat di kanan** | Seret untuk lompat jauh. Label tanggal muncul di sebelahnya, jadi mudah mencari foto bulan tertentu |
| 🏷️ **Lencana** | Durasi di video, bintang di favorit. Ukuran file muncul di isi album saat diurut berdasarkan ukuran. Lencana otomatis hilang saat kolom sangat rapat |
| 🧮 **Total di judul** | Jumlah file dan total ukuran ditampilkan di bawah judul |

### Mode Swipe (Keep / Erase)

Tekan tombol **Swipe** di layar mana pun untuk mulai memilah. Cakupannya mengikuti
layar asalnya: semua, foto saja, video saja, atau satu album.

| | |
|---|---|
| 👆 **Geser atau tombol** | Kiri = Erase, kanan = Keep, tombol tengah = Undo |
| ⭐ **Geser ke bawah** | Tandai Favorit (otomatis Keep juga). Geser lagi untuk melepas |
| 🤚 **Nyaman satu tangan** | Tombol berdekatan di bawah, bisa ditukar ke kiri atau kanan (**Swap**) dan pilihanmu diingat |
| 🗂️ **Pilih kelompok** | Semua, per bulan, per minggu, atau per folder |
| 📊 **Urutkan** | Terbaru, terlama, nama, terbesar, terkecil |
| ⏭️ **Skip** | Lewati media yang sudah ditandai supaya fokus ke yang belum dipilah. Pilihan diingat |
| ↩️ **Undo berlapis** | Batalkan langkah sebelumnya berulang kali, termasuk tanda favorit |
| 🧭 **Daftar thumbnail** | Ikon warna kecil di bawah menunjukkan mana yang Keep dan Erase. Ketuk untuk loncat |
| 📌 **Info di layar** | Posisi dan total ukuran folder di atas. Di bawah: tanggal, ukuran, resolusi, durasi, fps, perangkat, dan status KEEP / ERASE / BELUM DIPILIH. Teks panjang berjalan otomatis |
| 🧮 **Penghitung Erase** | Total file dan ukuran yang ditandai tampil di samping tombol Erase. Ketuk untuk membuka panel Erase |
| 🔍 **Zoom dua jari** | Berlaku untuk foto dan video, sampai 6x. Tombol dan panel menghilang saat zoom, dan zoom kembali sendiri setelah 3 detik kecuali jari masih menempel |
| 👆👆 **Ketuk dua kali** | Zoom masuk ke titik yang diketuk dan bertahan sampai diketuk dua kali lagi |
| 🎬 **Video** | Autoplay, berulang, slider, mute, play/pause. Otomatis jeda saat aplikasi ke latar belakang |

### Mode Select (pilih banyak)

Tombol **Select** ada di pojok kanan atas setiap galeri.

| | |
|---|---|
| ☑️ **Ketuk** | Pilih atau batal pilih satu item |
| ✋ **Tahan tombol Select** | Pilih semua item di layar itu |
| ✊ **Tahan satu item** | Langsung masuk mode select dengan item itu terpilih |
| ↔️ **Geser kiri-kanan** | Seret kotak seleksi biru. Mulai dari item belum terpilih = memilih, dari item terpilih = melepas |
| ↕️ **Geser atas-bawah** | Tetap scroll biasa |
| 🧲 **Tepi layar** | Saat menyeret dekat tepi atas atau bawah, grid scroll otomatis |
| ☑️ **Ceklis di tiap tanggal** | Saat mode select aktif dan pembatas tanggal tampil, setiap judul tanggal punya ceklis di kanan. Ketuk judul = pilih (atau lepas) semua media hari itu. Ceklis penuh = semua terpilih, tanda strip = sebagian |
| 📆 **Rentang tanggal** | Tahan satu judul tanggal lalu seret ke judul tanggal lain: semua media dari tanggal pertama sampai tanggal terakhir ikut terpilih (atau terlepas, bila hari pertama sudah terpilih penuh). Dekat tepi layar, grid scroll otomatis. Berlaku di grid biasa maupun grid rapat |

Aksi untuk item terpilih: **Favorit**, **Salin**, **Potong**, dan **Erase**.
Tombol Kembali keluar dari mode select.

### Penampil layar penuh

Ketuk media mana pun untuk membukanya. Geser kiri-kanan untuk pindah media.
Bar sistem disembunyikan supaya layar benar-benar penuh, dan poni kamera dihormati.

| | |
|---|---|
| 🖼️ **Foto utuh** | Tidak pernah terpotong. Cubit sampai 8x |
| 🔄 **Putar foto** | Putar dengan dua jari, otomatis mengunci ke kelipatan 90°. Putaran diingat per foto, hanya di dalam Pilah (file asli tidak diubah) |
| 👆👆 **Ketuk dua kali** | Zoom masuk atau keluar di titik yang diketuk |
| 🎯 **Tengah** | Zoom selalu berpusat di tengah layar, berguna untuk video |
| 🙈 **Ketuk sekali** | Sembunyikan atau tampilkan kontrol |
| 🗑️ **Erase dan Undo** | Tandai langsung dari penampil. Item bertanda disembunyikan dari urutan, dan Undo membawamu kembali ke item itu |
| 📤 **Aksi cepat** | Info detail, bagikan, salin, potong, favorit, undo, erase |
| 🏁 **Latar foto transparan** | Untuk PNG, WebP, GIF, AVIF muncul tombol di bar atas. Ketuk untuk ganti latar: papan catur (kotak terang dan gelap), putih, atau hitam. Pilihan diingat |
| ℹ️ **Info detail** | Nama, lokasi, tanggal, ukuran, resolusi, durasi dan fps (video), serta merek dan model perangkat (foto) |

### Video

| | |
|---|---|
| ▶️ **Autoplay** | Video langsung main begitu halamannya berhenti |
| 🎚️ **Slider panjang** | Play/pause di kiri, waktu berjalan di kanan |
| ⏩ **Ketuk dua kali ala YouTube** | Kiri mundur, kanan maju. Mulai 1 detik, naik dua kali lipat tiap 2 ketukan beruntun (1, 1, 2, 2, 4, 4, 8, 8 detik dan seterusnya). Ketukan dua kali di **tengah** layar dipakai untuk zoom |
| 🐢 **Kecepatan** | 0,25x sampai 3x. Nada suara tetap normal |
| 🔁 **Ulang** | Satu video, seluruh folder (berputar ke video berikutnya), atau mati |
| 🔇 **Mute** | Satu ketukan |
| 📱 **Mode landscape** | HP tetap tegak, tampilan diputar. Tombol aksi pindah ke panel kiri dan kanan (termasuk Favorit), tombol play/pause diperbesar dan sejajar dengan tombol di atasnya, slider dibuat ramping, dan UI hilang sendiri setelah 3 detik tanpa sentuhan. Seperti potret, video hanya bisa digeser saat UI tampil |
| ⏭️ **Next / Previous** | Next langsung ke video berikutnya. Previous: sekali ketuk kembali ke awal, dua kali ketuk ke video sebelumnya. Foto dilewati di landscape |
| 🔋 **Hemat** | Pemutar dijeda otomatis saat aplikasi ke latar belakang |

### Album, salin, dan pindah

| | |
|---|---|
| 📁 **Daftar album** | Cubit untuk ubah ukuran kotak. Urutkan: terbaru, nama, terbesar, terkecil |
| 📂 **Isi album** | Sama seperti galeri, plus urutan (terbaru, terlama, nama, terbesar, terkecil) dan saklar pembatas tanggal. Pengaturan diingat |
| 📋 **Salin dan potong** | Dari mode select atau penampil. Spanduk kecil mengingatkan apa yang sedang dibawa |
| 📌 **Tempel** | Buka album tujuan lalu ketuk ikon tempel, atau ketuk ikon di kotak album langsung dari daftar |
| ✅ **Pindah aman** | Pindah meminta izin tulis ke sistem Android, lalu mengubah folder tujuan |
| 🚫 **Cegah salah** | Kalau file sudah ada di folder tujuan, kamu diberi tahu dan tidak ada yang diubah |

### Favorit

Tandai lewat geser ke bawah di mode Swipe, atau lewat mode Select.

| | |
|---|---|
| ⭐ **Tab Favorit** | Semua media berbintang di satu tempat, ada bintang di pojok kotaknya |
| 🔀 **Dua tampilan** | Pembatas "tanggal • folder", atau daftar album. Pilihan diingat |
| 📦 **Salin semua ke folder Favorite** | Foto ke `Pictures/Favorite`, video ke `Movies/Favorite` |
| 🧹 **Salin semua dan hapus tanda** | Seperti di atas, lalu tanda bintang dilepas |
| ✂️ **Pindah semua** | Pindahkan seluruh favorit ke folder Favorite. Selalu ada dialog konfirmasi |

### Panel Erase

Tempat semua media bertanda Erase menunggu keputusanmu.

| | |
|---|---|
| 🔢 **Lencana jumlah** | Angka di ikon Erase menunjukkan berapa file yang menunggu |
| 📊 **Ringkasan** | Jumlah file dan total ukuran yang akan dihapus |
| 🖼️ **Tampilan seperti tab utama** | Grid, header tanggal, ukuran di tiap media, tombol Select, dan tahan media untuk memilih sama seperti tab Foto & Video. Cubit untuk zoom, dibatasi **1 sampai 6 kolom** |
| 👁️ **Preview** | Ketuk media untuk melihatnya di penampil. Tombol sampah di penampil menjadi **Restore** hijau (panah melingkar); Undo menandai erase lagi |
| ✅ **Ceklis di tiap media** | Ketuk ceklis untuk memilih. Di 1 kolom ceklis menempel di pojok layar dan tidak ikut bergeser; saat media berikutnya mendekat, ceklis lama terdorong bersama medianya dan digantikan ceklis media berikutnya |
| ♻️ **Restore** | Tombol sampah di tab utama diganti tombol hijau berpanah melingkar: batalkan tanda, file kembali muncul di galeri. Tanpa pilihan, tombolnya berlaku untuk semua yang tampil |
| 🗑️ **Hapus permanen** | Tombol merah (semua yang tampil, atau yang terpilih). Ada dialog konfirmasi berisi jumlah file dan ukuran, lalu konfirmasi resmi dari sistem Android |
| ↕️ **Urutan** | Menu titik tiga: **masuk erase** terbaru / terlama (pembatas tanggal mengikuti tanggal masuk erase), atau **ukuran** terbesar / terkecil |
| 🎞️ **Filter Video / Foto** | Tombol Video / Foto di bar bawah juga menyaring tab Erase, sama seperti Favorit dan Album |

---

## Tap pindah foto, kunci favorit, slider album

- **Tap kiri / kanan:** di penampil foto, seperempat layar kiri = foto sebelumnya, seperempat kanan = berikutnya, dengan UI tampil maupun tersembunyi. Bagian tengah: ketuk = tampil / sembunyi UI, ketuk dua kali = zoom. Tidak berlaku di mode Swipe dan video.
- **Banding foto:** tingkat dan posisi zoom ikut ke foto berikutnya. Foto di sekitar sudah disiapkan (2 di tiap sisi, 1 saat zoom).
- **Favorit terkunci:** tidak bisa ditandai Erase atau dihapus. Lepas dari Favorit dulu.
- **Slider album:** di daftar Album, geser naik / turun di tepi kanan untuk memilih, geser ke kiri ke namanya lalu lepas untuk membuka.

## Pilah Viewer (file laptop dibuka dari HP)

Ikon kedua di HP. Foto dan video tetap di laptop (mis. SD card), tampilannya sama seperti Pilah, dan tidak bercampur dengan galeri HP.

### Menjalankan server di laptop

1. Pasang Python 3.9 atau lebih baru (centang **Add Python to PATH**).
2. Jalankan `server/jalankan.bat` dan isi drive-nya, atau: `python -m pip install pillow` lalu `python server/pilah_server.py D:\`
3. Catat **alamat** dan **PIN** yang tampil.
4. Opsional: `ffmpeg` (thumbnail dan durasi video), `pip install pillow-heif` (HEIC).

### Menghubungkan HP

HP dan laptop harus satu jaringan (WiFi atau USB tethering). Buka **Pilah Viewer**, isi alamat dan PIN, lalu **Hubungkan**. Berikutnya tersambung otomatis selama server menyala. Untuk USB tethering, pakai IP adapter USB dari `ipconfig`.

### Yang bisa dilakukan

- **Cepat dilihat:** grid memakai thumbnail, penampil memakai preview seukuran layar (cache HP maksimal 300 MB), file asli hanya diambil saat zoom.
- **Hapus:** file pindah ke `.trash` di SD card dan tampil di tab Erase. Bisa dikembalikan dari HP. Hapus permanen hanya kalau semua yang dipilih sudah di `.trash`.
- **Favorit:** disimpan di SD card.
- **Salin / pindah:** antar folder laptop, dari HP ke laptop, dan dari laptop ke HP (`DCIM/Laptop`). Pindah dari HP meminta izin hapus dari Android.

### Data di komputer dan keamanan

- SD card: `.pilah/` (PIN, favorit, thumbnail) dan `.trash/`. SD card harus bisa ditulisi (saklar LOCK terbuka).
- Laptop: preview di `%TEMP%\pilah_preview` (tidak terhapus otomatis).
- PIN 6 digit, jeda 1 menit setelah 5 kali salah. Koneksi HTTP **tanpa enkripsi**: pakai di jaringan sendiri, jangan WiFi umum.

## Cara pakai

1. Buka aplikasi dan izinkan akses foto dan video.
2. Jelajahi di tab **Foto/Video** (semua, foto saja, atau video saja), **Album**, atau **Favorit**.
3. Tekan tombol **Swipe** untuk mulai memilah. Geser kiri Erase, kanan Keep, bawah Favorit.
4. Buka tab **Erase**, periksa ulang, restore yang salah tandai.
5. Hapus permanen, lalu konfirmasi di dialog Android.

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

## Thumbnail mini

Untuk grid rapat (8 kolom ke atas), Pilah membuat thumbnail 96px untuk semua media dan menyimpannya
dalam lembar WebP (64 thumbnail per lembar) di penyimpanan aplikasi, sekitar 100-135 MB untuk 19 ribu media (perkiraan).
Saat kolom sangat rapat, lembar didekode pada resolusi lebih kecil (48px atau 24px) supaya hemat memori.
Di 8 sampai sekitar 12 kolom, tile (kira-kira 90 sampai 135 piksel di HP lebar 1080 piksel) memakai lembar 96px
yang diperbesar sedikit: terlihat agak lembut, bukan kotak-kotak, dan memang dimaksudkan sebagai siluet untuk mencari foto.
Pembuatan pertama jalan di latar belakang dari media terbaru ke terlama dan bisa dilanjutkan bila aplikasi
ditutup; selama belum selesai, muncul keterangan "Menyiapkan pratinjau" dan tile yang belum siap tampil
kosong. Menghapus data aplikasi menghapus cache ini dan dibuat ulang otomatis.

## Privasi dan izin

Memilah, menandai, dan melihat galeri terjadi di perangkatmu. Tanda Keep, Erase, dan Favorit disimpan lokal di perangkat.
Izin internet dipakai untuk dua hal: membuka dan mengunduh link foto atau video web lewat "Buka dengan" Pilah, dan Pilah Viewer yang terhubung ke server di laptopmu sendiri. Foto HP hanya terkirim ke laptop kalau kamu memilih Salin atau Pindah dari HP.

| Izin | Untuk apa |
|---|---|
| `INTERNET` | Link web lewat "Buka dengan" dan koneksi Pilah Viewer ke laptop |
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
| `App.kt` | Navigasi tab, filter Foto/Video, state bersama, hapus permanen, salin dan pindah |
| `Data.kt` | Query MediaStore, grouping, urutan, penyimpanan tanda |
| `Gallery.kt` | Grid galeri, slider cepat, mode select, daftar dan isi album |
| `Favorites.kt` | Tab Favorit |
| `Thumb.kt` | Thumbnail kecil dan cache memori |
| `ThumbSheets.kt` | Cache thumbnail mini (lembar WebP) untuk grid rapat |
| `CoarseGrid.kt` | Grid rapat berbasis Canvas: scroll, cubit, ketuk, seret-pilih |
| `Swipe.kt` | Mode swipe Keep/Erase |
| `Viewer.kt` | Zoom dan video untuk mode swipe |
| `FullViewer.kt` | Penampil layar penuh |
| `ExternalViewer.kt` | Penampil "Buka dengan" dari app lain + tombol Download ke folder Download |
| `TrashScreen.kt` | Tab Erase (EraseTab): grid seperti tab utama, restore, hapus permanen, urutan |
| `FileOps.kt` | Salin, pindah, bagikan |
| `Info.kt` | Info media (EXIF, resolusi, durasi) |
| `AlbumCache.kt` | Cache ringkasan album di disk, supaya tab Album langsung tampil saat cold start |
| `LocateIcons.kt` | Ikon tombol "cari media" di viewer (media + 1 panah / 2 panah) |
| `StartSnapshot.kt` | Snapshot layar pertama di disk + log waktu start (`PilahStart`) |

</details>

## Cold start

Layar pertama tidak menunggu MediaStore. Urutannya: (1) `StartSnapshot` (file kecil di
disk dari sesi sebelumnya: media terbaru, favorit, isi folder terakhir) dibaca langsung,
layar tampil seketika; daftar album dari `AlbumCache`; (2) setelah layar tergambar,
seluruh media dimuat di latar belakang lalu menggantikan daftar sebagian; (3) thumbnail
mini dibuat paling akhir. Tanpa snapshot (peluncuran pertama) dipakai query kecil
(150 terbaru + favorit + folder terakhir). Yang disimpan untuk sesi berikutnya: folder
album yang sedang dibuka atau tab Album (daftar album); selain itu app membuka Foto & Video. Waktu tiap tahap bisa
dilihat di logcat dengan filter tag `PilahStart`.

## Media erase di galeri

Menu titik tiga (Foto & Video dan isi folder) punya "Tampilkan media erase". Saat aktif, media yang
ditandai erase tetap tampil gelap dengan ikon erase; yang berdekatan dilipat jadi satu tile "+N"
(ketuk = buka, ketuk dua kali pada tile terbuka = lipat lagi). Ketuk media erase membuka preview
mode restore. Pilihan (select) tidak bisa mencampur media erase dengan media biasa; pilihan media
erase memakai outline hijau dan tombol restore, pilihan biasa outline biru. Grid rapat (kolom sangat
banyak) tetap menyembunyikan media erase.

## Tanda tangan APK

Kunci tanda tangan tidak ada di repo. Build GitHub memakainya dari Secrets
(`PILAH_KEYSTORE_BASE64`, `PILAH_KEYSTORE_PASSWORD`, `PILAH_KEY_ALIAS`, `PILAH_KEY_PASSWORD`)
supaya APK bisa diperbarui tanpa uninstall. Fork atau build lokal tanpa secret itu otomatis
memakai kunci debug bawaan Android, jadi tetap bisa dibuild dan dimodifikasi; untuk update
tanpa uninstall, buat keystore sendiri dan isi Secrets yang sama di fork masing-masing.

## Status

Pilah aktif dikembangkan dan masih diuji. Yang belum diuji menyeluruh:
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
