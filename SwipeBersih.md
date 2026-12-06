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
| Gallery.kt | Grid galeri (cubit zoom, pembatas hari), penanda foto terakhir (grid biasa), LastViewed, tab Foto/Video, daftar Album, isi Album |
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
- 1.3 (belum di-build/dites): urutan tombol swipe jadi Erase-Undo-Keep; thumbnail bertingkat, Media.key dihitung sekali; di atas 12 kolom tile digambar ringan (ThumbLite, satu node per tile) dan tidak bisa dibuka; ketuk = kedipan border + Toast, tiba di 12 kolom = kedipan border; tahan = select.
- Fix kedip tile di grid rapat (13-14 kolom): penyebabnya lembar thumbnail 96px (1,2 MB per lembar) di rentang kolom itu; muatan layar + prefetch melebihi cache 48 MB, jadi LRU membuang lembar yang sedang digambar lalu dekode ulang terus (kedip hitam bergantian). Perbaikan (belum di-build/dites): lodFor boleh memperbesar thumbnail sampai 18% (13-14 kolom pakai lembar 48px), cache dibagi dua (besar dan lembar kasar 24px sebagai cadangan buram, ukuran menyesuaikan memori HP), prefetch dipanggil sebelum menggambar supaya lembar yang kelihatan paling baru dipakai.
- Update 8 (belum di-build/dites): OpenCols 12 -> 7, jadi grid rapat (Canvas dari lembar thumbnail mini) mulai di 8 kolom. Fokus-zoom: tahan 1 detik di satu tile pada grid rapat (tidak sedang select) menandai tile dengan border biru, menganimasikan colsF ke OpenCols dalam 0,8 detik sambil menjaga tile itu di layar (CoarseGrid memakai FocusZoom sebagai jangkar scroll, meluncur ke tengah), lalu animateScrollToItem supaya tile di tengah di grid biasa; sentuhan baru membatalkan. Tahan = select di grid rapat dihapus (pakai tombol Select). Mode select: ceklis di tiap pembatas tanggal (grid biasa: Icon di baris judul; grid rapat: digambar di Canvas), ketuk judul = pilih/lepas satu hari, tahan judul lalu seret ke judul/tile lain = pilih rentang hari (DayGroups di Gallery.kt).
- [ ] Cek: tahan 1 detik di 8, 20, dan 60 kolom (tile ke tengah, berhenti di 7 kolom)
- [ ] Cek: ceklis tanggal di grid biasa dan grid rapat, termasuk seret antar tanggal dan scroll tepi
- [ ] Cek: tampilan 8-12 kolom (lembar 96px diperbesar) cukup jelas sebagai siluet dan tidak berkedip
- Update 9 (belum di-build/dites): fokus-zoom (tahan 1 detik, zoom otomatis) diganti kaca pembesar. Di grid rapat (8 kolom ke atas), tahan 600 ms (LensHoldMs) di satu tile: tile lain digelapkan, petunjuk "Pilih foto yang dituju" di atas, kaca pembesar berpusat di tile itu (digeser seperlunya supaya tidak keluar layar) berisi n x n tile tetangga dengan urutan grid tetap (Lens, lensCells, lensN di CoarseGrid.kt; n = 7 mulai 34 kolom, 5 di bawahnya; tile di dekat tepi membuat kotak bergeser, bukan kosong; garis tipis di batas hari). Thumbnail kaca pembesar dimuat tajam lewat ThumbCache (cadangan buram dari lembar mini). Dua cara pilih: tahan terus lalu geser jempol (border tile yang akan dipilih mengikuti, lepas = buka, lepas di luar kaca = tutup) atau lepas jari tanpa menggeser (kaca tetap, ketuk tile = buka, ketuk di luar atau Back = tutup). Foto dibuka langsung tanpa zoom lagi; jumlah kolom grid tidak berubah. Penanda foto terakhir dilihat: FullViewer melapor halaman terakhir (onPage) ke LastViewed, grid yang baru tampil setelah viewer ditutup mengambilnya sekali. Sampai MarkerXCols = 12 kolom: border tile berkedip 3x. Di atas 12 kolom: huruf X besar berpusat di tile (blok putih polos), diam 100 ms, mengecil dengan easing diikuti lingkaran yang berakhir mengelilingi tile, lalu memudar (drawMarkerX). Tile di luar layar digulirkan ke tengah dulu. Sentuhan menghentikan penanda. Kaca pembesar hanya di grid rapat; grid biasa (sampai 7 kolom) tetap ketuk = buka, tahan = select.
- [ ] Cek: tahan 600 ms di 8, 20, 34, dan 60 kolom (ukuran 5x5 / 7x7, tile dekat tepi layar dan tepi grid, baris terakhir yang tidak penuh)
- [ ] Cek: geser jempol dari tahan ke foto lalu lepas; lepas jari lalu ketuk foto; lepas di luar kaca = tutup; Back menutup
- [ ] Cek: setelah foto dibuka lalu viewer ditutup, grid masih di jumlah kolom dan posisi semula
- [ ] Cek: penanda terakhir dilihat di 5, 10, 13, 40 kolom, termasuk geser beberapa foto di viewer dan foto yang di luar layar
- Update 10 (belum di-build/dites): kaca pembesar dibuka dengan ketuk (bukan tahan 600 ms; LensHoldMs dihapus). Ketuk di mode select tetap memilih. Bug penanda foto terakhir diperbaiki: markKey di MediaGrid sekarang state yang di-null-kan setelah penanda selesai, disentuh, atau jumlah kolom berubah, jadi tidak diputar ulang (kedip + gulir ke foto itu) tiap grid berpindah antara grid rapat dan grid biasa saat cubit.
- [ ] Cek: ketuk foto di grid rapat membuka kaca; ketuk foto di kaca membuka viewer; ketuk di luar kaca / Back menutup
- [ ] Cek: buka foto, kembali, penanda main sekali; cubit dari rapat ke 7 kolom tidak memunculkan kedip foto terakhir atau gulir otomatis
- Update 11 (belum di-build/dites): fix grid rapat (CoarseGrid) menimpa panel di atasnya: Canvas tidak memotong gambar di luar batas, jadi baris yang separuh tergulir ke atas tergambar di atas ScreenBar. Box terluar CoarseGrid sekarang clipToBounds.
- [ ] Cek: scroll pelan di grid rapat (8-60 kolom), baris paling atas terpotong rapi di bawah panel; penanda X tidak keluar dari area grid
- Update 12 (belum di-build/dites): fix build: markKey di MediaGrid dideklarasikan setelah dipakai di LaunchedEffect(cols) (Unresolved reference), dipindah ke atasnya. OpenCols 7 -> 6 (grid rapat mulai 7 kolom). Baru: DirectOpenCols = 12: di grid rapat 7-12 kolom ketuk langsung membuka foto; kaca pembesar hanya di 13+ kolom. lensN: linear dari LensMinN = 4 (13 kolom) ke LensMaxN = 7 (MaxCols); ukuran genap membuat tile yang diketuk sedikit di kanan-bawah titik tengah. Kedipan border tepi sekarang saat tiba di 12 kolom atau kurang (sebelumnya OpenCols).
- [ ] Cek: 7-12 kolom ketuk langsung buka (lembar thumbnail 96px diperbesar di 7-8 kolom, apakah cukup jelas); 13+ kolom ketuk = kaca pembesar 4x4 sampai 7x7
- Update 13 (belum di-build/dites): fix bug.
  - Grid rapat berkedip/buram di sekitar 11-18 kolom, dan berat saat urut ukuran: lembar thumbnail 96px (1,2 MB) yang dibutuhkan layar + prefetch melebihi cache, jadi lembar dibuang lalu didekode ulang terus (tile bergantian tajam dan buram). Urutan ukuran memperparah karena foto bertetangga berasal dari lembar acak (ratusan lembar berbeda per layar). Perbaikan di ThumbSheets/CoarseGrid: SheetCounter menghitung lembar berbeda yang dibutuhkan layar; fitLod menurunkan resolusi (96 -> 48 -> 24px) jika melebihi 60% kapasitas cache; prefetch berhenti di 85% kapasitas; permintaan dekode yang tidak diminta lagi 20 gambar terakhir dilewati (nextFrame/wanted); cache lembar besar maxMem/7 (28-72 MB), lembar kasar maxMem/8 (24-40 MB). Efek samping: urutan ukuran di grid rapat tampil lebih buram dari urutan tanggal.
  - Urutan dipisah dari menu titik tiga: SortButton (ikon sort) di Foto/Video, Favorit, dan isi Album; titik tiga hanya berisi pembatas tanggal (dan menu Favorit). MediaTab dan Favorit sekarang punya urutan (disimpan: Store.mediaSort, favSort). Viewer dibuka dengan daftar yang sudah diurutkan.
  - Default 4 kolom (colsF dan albumColsF) saat app baru dibuka.
  - Mode swipe: foto yang digeser ke bawah (favorit) menimpa panel bawah karena Box viewer zIndex 1 tanpa clip; sekarang clipToBounds saat tidak di-zoom.
  - Cubit grid: pinchedCols (Gallery.kt): perubahan kolom dalam skala log dikali bobot 1,7 (1 kolom) sampai 0,45 (kolom maksimum), jadi ringan di awal dan tidak melompat di kolom banyak. Dipakai di MediaGrid, CoarseGrid, AlbumList. Cubit zoom foto/video di viewer tidak diubah.
- [ ] Cek: 11-18 kolom tidak berkedip/buram saat scroll, urut tanggal
- [ ] Cek: urut ukuran di 5, 11, 18, 40 kolom ringan (boleh lebih buram)
- [ ] Cek: ikon urutan muncul di Foto, Video, Favorit, isi Album; titik tiga tetap bisa dibuka
- [ ] Cek: geser bawah di mode swipe, foto tidak menimpa tombol
- [ ] Cek: rasa cubit grid (awal 4 kolom ke 1-2 dan ke 20-60)
- Update 14 (belum di-build/dites): urut ukuran di grid rapat masih berat (update 13 hanya menurunkan resolusi). Sekarang ada dua set lembar thumbnail: set tanggal (s<N>.webp, index.bin) dan set ukuran (z<N>.webp, indexz.bin; nomor lembar mulai SIZE_SHEET_BASE = 65536). ThumbSheets.sync membuat set tanggal dulu, lalu set ukuran (loadSmall lagi dari sistem, urut ukuran terbesar ke terkecil), keduanya via build(SetState). Grid yang diurutkan per ukuran (MediaGrid showSize = true -> CoarseGrid sizeOrder) memakai slotOfSized: slot set ukuran jika ada, jika belum kembali ke set tanggal. Terkecil-ke-terbesar memakai set yang sama (urutan dibalik). Media baru ditambahkan di akhir tiap set. Cache lama (index.bin) tetap dipakai; indexz.bin yang hilang/rusak hanya membuat ulang set ukuran. Teks kemajuan "Menyiapkan urutan ukuran a/b" tampil di grid urut ukuran selama set ukuran dibuat. Tambahan penyimpanan kira-kira sebesar set tanggal.
- [ ] Cek: pertama kali, set ukuran selesai dibuat (progress), lalu urut ukuran di 5, 11, 18, 40 kolom ringan dan tajam seperti urut tanggal
- [ ] Cek: ukuran penyimpanan app (cache lembar kira-kira dua kali)
- [ ] Cek: tambah foto baru lalu urut ukuran: foto baru muncul di urutan yang benar (grid), thumbnail-nya tidak kosong
