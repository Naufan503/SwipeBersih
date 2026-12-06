# Pilah (dulu SwipeBersih): catatan untuk update dan fix bug

Status (6 Des 2026): sudah dicoba pemilik app dan berjalan normal. Checklist di bawah belum dicek satu per satu.

## Kebutuhan (dari pemilik app)
- Hapus foto/video cepat: swipe atau tombol Keep, Undo (tengah), Erase.
- Tombol berdekatan untuk satu tangan, bisa dipindah ke kiri atau kanan.
- Atas: nama folder dan tombol panel Erase. Thumbnail (ikon warna keep/erase) di bawah, dekat tombol.
- Grouping per bulan, minggu, folder; urut tanggal atau ukuran.
- Menandai hanya mencatat lokasi file. Tanda tersimpan setelah app ditutup.
- Panel Erase: restore/batal, hapus permanen dengan verifikasi.
- Foto tampil utuh tanpa crop. Video autoplay, slider, mute, play/pause.
- Zoom dua jari (foto dan video): UI hilang, kembali setelah 3 detik kecuali jari masih menempel.

## Teknis
Android native, Kotlin + Jetpack Compose, minSdk 30, compileSdk/targetSdk 35,
AGP 8.7.3, Kotlin 2.0.21, Gradle 8.9, JDK 17, Media3 1.5.1, Coil 2.7.0.

## File (app/src/main/java/com/swipebersih/app/)
| File | Isi |
|---|---|
| MainActivity.kt | Izin media, setup Coil |
| Data.kt | Query MediaStore, grouping, sort, Store (tanda) |
| App.kt | Navigasi tab (Video, Foto, Album, Erase), state bersama, hapus permanen, salin/pindah |
| Gallery.kt | Grid galeri (cubit zoom, pembatas hari), tab Foto/Video, daftar Album, isi Album |
| Thumb.kt | Thumbnail kecil dari cache sistem (loadThumbnail), cache memori |
| FullViewer.kt | Viewer layar penuh: pager, zoom, rotate foto, video (speed, repeat, landscape), info |
| FileOps.kt | Salin, pindah, bagikan file; Clip |
| Swipe.kt | Mode swipe keep/erase (SwipeScreen, dulu App.kt) |
| Viewer.kt | Swipe, zoom, video untuk mode swipe |
| TrashScreen.kt | Panel Erase (sekarang tab), restore, konfirmasi |

## Perilaku
- SharedPreferences "marks": set URI `erase` dan `keep`, plus posisi tombol `right`.
- File hanya dihapus lewat `MediaStore.createDeleteRequest`, per 500 file.
- Kiri = erase, kanan = keep, ambang 28% lebar area preview. Zoom maksimal 6x.
- Undo hanya di memori; direset saat ganti grup atau urutan.
- Pilihan grup, urutan, dan posisi terakhir tidak disimpan.
- Video diputar berulang.

## Build
Android Studio: Build > Build APK. Atau GitHub Actions: workflow "Build APK".

## Checklist tes (belum dilakukan)
- [ ] Build berhasil
- [ ] Izin akses penuh dan sebagian (Android 14+)
- [ ] Tanda tetap ada setelah app ditutup
- [ ] Hapus permanen dan batal di dialog sistem (pakai file salinan)
- [ ] Hapus lebih dari 500 file
- [ ] Swipe, zoom, reset 3 detik pada foto dan video
- [ ] Slider, mute, pause saat app ke background
- [ ] Lancar dengan ribuan media (grouping dihitung di UI thread)

## Lapor bug
Sertakan: tipe HP, versi Android, langkah, yang diharapkan vs yang terjadi, dan pesan error/log.
Kirim juga file ini bersama ZIP kode terbaru.

## Riwayat
- 1.0: versi awal.
- 1.1 (belum di-build/dites): total file dan size yang ditandai di samping tombol Erase; posisi dan total size folder di atas; tanggal, size media, status KEEP/ERASE di bawah; opsi lewati yang sudah ditandai (disimpan); label swipe berkotak.
- 1.2 (belum di-build/dites): deretan thumbnail dipindah ke bawah, di atas tombol.
- 1.3 (belum di-build/dites): tombol Skip (ikon + teks) di kiri atas thumbnail, status KEEP/ERASE sejajar di kanan; thumbnail tetap di atas tombol; info media (tanggal • size / perangkat dari EXIF / resolusi, durasi, fps) di baris paling bawah sejajar tombol, pindah sisi mengikuti tombol; tombol pindah sisi (swap) dipindah ke header. Info.kt baru. Perangkat kosong untuk video.
- 1.4 (belum di-build/dites): urutan info jadi tanggal • size, resolusi, perangkat; tombol bawah 60dp→68dp; tombol Swap dipindah dari header ke samping Skip (lebar sama, 100dp); teks perangkat yang tidak muat berjalan sendiri (diam 1,5 detik, geser, balik) dan bisa digeser jari; garis pembatas info gelap tipis, dekat warna latar tapi tetap terlihat (0xFF383838, 1dp).
- 2.0 (belum di-build/dites): mode galeri. Tab bawah Video, Foto, Album, Erase. Foto/Video: semua media, pembatas "Hari • tanggal", durasi di thumbnail video. Album: daftar folder dengan thumbnail terbaru; isi album tanpa pembatas, menu kanan atas untuk urut (tanggal/ukuran), pembatas tanggal, ukuran tampil di thumbnail saat urut ukuran. Cubit dua jari di grid: 1 sampai 40 kolom (MaxCols di Gallery.kt), thumbnail kecil dari cache sistem; 1 kolom = rasio asli. Viewer layar penuh: tap sembunyi/munculkan tombol, zoom, rotate foto (kelipatan 90, tersimpan di preview saja), tombol info, share, copy, cut, undo, erase. Video: speed (pitch tetap), repeat video/folder/off, tampilan landscape (HP tetap potret, UI hilang sendiri 3 detik). Copy/cut ditempel lewat ikon tempel di Album. Media yang ditandai Erase disembunyikan dari galeri. Mode swipe dibuka lewat tombol Swipe di tiap daftar.

## Checklist tambahan 2.0 (belum dites)
- [ ] Build berhasil (belum pernah dikompilasi)
- [ ] Cubit zoom grid halus, zoom-out ke 40 kolom tidak lag dengan ribuan media
- [ ] Rotate foto tersimpan setelah app ditutup
- [ ] Video landscape: kontrol bisa disentuh, UI hilang sendiri
- [ ] Repeat folder pindah ke video berikutnya
- [ ] Salin dan pindah ke album lain (folder tujuan Download/lainnya bisa ditolak sistem)

## Perubahan nama dan ikon (belum di-build/dites)
- Nama aplikasi: Pilah. Package/applicationId tetap com.swipebersih.app agar tanda Keep/Erase lama tidak hilang.
- Ikon baru: kartu foto miring + panah dua arah, monokrom (latar 0xFF202020). Adaptive icon + lapisan monochrome (tema ikon Android 13+) di res/drawable/ic_launcher_*.xml dan res/mipmap-anydpi/.
- Artefak workflow: Pilah-apk.
- [ ] Cek ikon di launcher (bulat, kotak, tema ikon)
- 1.2 (belum di-build/dites): thumbnail diminta sesuai ukuran kotak di layar (tidak lebih), 1 kolom juga pakai thumbnail; mode select (tombol Select, tahan = pilih semua, tahan item, drag selection geser kiri-kanan, salin/potong/erase massal); viewer: area aman poni kamera, opsi video di kanan saat landscape, slider paling bawah, ketuk = play/pause, double tap seek 1,1,1,1,1,2,2,... dtk, toggle zoom tetap di tengah, geser antar video hanya saat UI tampil; salin/pindah memilih folder tujuan valid dan menampilkan alasan gagal.
- 1.3 (belum di-build/dites): tab Favorit (bintang, geser bawah di mode swipe; salin/pindah semua ke folder Favorite), tanda bintang di galeri, slider scroll + label tanggal, landscape video: kolom kiri/kanan + geser antar video (lewati foto), double tap tengah = zoom, panel potret transparan, double tap zoom di mode swipe, urutan album (nama/terbaru/ukuran) dan album bisa dicubit, mode swipe dibuka di folder yang sedang dilihat.
- 1.2 (belum di-build/dites): posisi scroll galeri tetap setelah viewer/swipe ditutup; label tanggal slider tidak terpotong lagi; tombol next video di landscape langsung ke video berikutnya; tombol play/pause landscape diperbesar; tab Foto dan Video digabung (default semua, ketuk Foto = foto saja, ketuk lagi = semua; sama untuk Video), latar bulat menyatu saat tampilan semua.
- 1.3 (belum di-build/dites): urutan tombol swipe jadi Erase-Undo-Keep; thumbnail bertingkat, jeda muat 140 ms di atas 12 kolom, Media.key dihitung sekali; di atas 8 kolom tile tanpa penangkap ketukan sendiri, diganti satu penangkap grid: double tap zoom bertahap (anchor di jari), ketuk 4x cepat = 8 kolom, ketuk sekali = Toast petunjuk.
