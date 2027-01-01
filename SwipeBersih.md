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
| TrashScreen.kt | EraseTab: tab Erase memakai MediaGrid yang sama dengan tab utama, restore, hapus permanen, urutan |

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
- Update 13 (belum di-build/dites): grid rapat di 7-10 kolom pecah/buram karena tile (>96px) menggambar lembar mini 96px yang diperbesar. Kini, kalau tile lebih besar dari ThumbSheets.CELL (96px, otomatis menurut lebar layar), CoarseGrid memuat thumbnail tajam dari ThumbCache untuk baris yang kelihatan + 2 baris di atas/bawah (collectLatest: batal saat scroll pindah baris, lewat loadGate), dan menggambarnya menggantikan lembar. Selama belum siap tetap lembar mini. Di 11+ kolom (tile <= 96px) tidak ada perubahan.
- [ ] Cek: 7-10 kolom gambar jelas setelah sekejap; scroll cepat tidak berat / tidak ada tile kosong; memori tidak membengkak
- Update 14 (belum di-build/dites): filter Video / Foto (state `filter` di App.kt) kini juga dipakai Favorit dan Album. MediaFilter.accepts / tag. Daftar album (hitungan, cover, ukuran dihitung dari media yang lolos), isi album, daftar favorit, swipe dari Favorit / isi album (SwipeReq kind = filter.swipeKind), dan "Salin / Pindah semua" Favorit (favCopyAll / favCutAll, supaya jumlah di dialog sama dengan yang diproses) ikut filter. Judul menampilkan "• Video" / "• Foto" (FavoriteScreen.filterLabel, AlbumList.title). gridState diberi kunci filter. Bar bawah: di Favorit / Album tombol Video / Foto menyala sesuai filter (tidak menyala = semua); ketuk tombol yang menyala di sana = filter mati di tempat; ketuk tombol yang mati = pindah ke Foto & Video seperti sebelumnya. Isi album yang jadi kosong karena filter otomatis kembali ke daftar album.
- [ ] Cek: Video aktif lalu buka Album / Favorit (hanya video, hitungan album benar); ketuk Video yang menyala di Album = semua; Erase tidak terpengaruh; Favorit "Salin semua" saat filter Video hanya menyalin video
- Update 15 (belum di-build/dites): tab Erase dirombak (TrashScreen.kt jadi EraseTab). Memakai MediaGrid + ScreenBar + SelectButton + SelectionActions yang sama dengan tab utama, jadi cubit zoom, tahan = select, drag select, pembatas tanggal, kaca pembesar tidak berlaku (maks 6 kolom) ikut sama. Beda: tombol sampah di SelectionActions menjadi restore hijau (Icons.Default.Replay, RestoreColor) lewat parameter `restore`, ditambah tombol hapus permanen merah (`onDeleteForever`, dialog konfirmasi lama). Tanpa pilihan: restore semua dan hapus semua yang tampil. MediaGrid dapat parameter baru `maxCols` (Erase = 6), `showChecks` (ceklis bulat di tiap media, ketuk = pilih; area ketuk lebih besar dari gambarnya), `dateOf` (pembatas hari memakai tanggal masuk erase). Di 1 kolom ceklis digambar StickyChecks: y = min(max(atas media + margin, margin), bawah media - margin - ukuran) dari info LazyGridState, jadi menempel di pojok layar selama media memenuhi layar dan terdorong keluar bersama dasar media. Urutan: EraseSort (masuk erase terbaru/terlama, ukuran terbesar/terkecil) disimpan di Store.eraseSort; waktu masuk erase disimpan di Store.erasedAt (set string "ms|key"), dicatat di App.update untuk key yang baru ditandai; entri lama tanpa waktu memakai tanggal medianya. Preview dari Erase: ViewerReq.restore = true -> FullViewer(restoreMode): daftar = media yang sedang di-erase, tombol sampah jadi restore, Undo menandai erase lagi. Filter Video / Foto bar bawah berlaku di Erase (HomeBar onFiltered). Tombol Swipe tidak ada di tab Erase (SwipeScreen melewati media yang sudah ditandai).
- [ ] Cek: Erase 1-6 kolom, ceklis (di 1 kolom: menempel, terdorong, digantikan saat scroll naik dan turun), tahan = select, drag select, header tanggal masuk erase, 4 urutan, filter Video / Foto
- [ ] Cek: preview dari Erase, restore dari penampil, Undo, restore dan hapus permanen dari grid (satu / terpilih / semua)
- Update 16 (belum di-build/dites), dari basis 15_1:
  - Filter Video/Foto di Favorit / Album / Erase jadi saklar (App.tapFilter): ALL menyala keduanya; ketuk tombol yang menyala = matikan jenis itu; satu-satunya yang menyala = kembali ke semua. Dua kali ketuk cepat (350 ms) pada tombol = buka tab Foto & Video; jenis yang diketuk sudah ada di filter sebelum ketukan pertama -> filter itu dipertahankan, kalau belum -> hanya jenis itu. Di tab Foto & Video perilaku lama (ketuk = hanya jenis itu, ketuk lagi = semua).
  - Erase: restore SEMUA minta konfirmasi (restore terpilih / dari preview tidak). Favorit / salin / potong / bagikan dibuang dari tab Erase (grid, SelectionActions onClip = null, FullViewer restoreMode). Info tetap.
  - Ceklis: SelectionState dibuat di App (selFor) sehingga pilihan tidak hilang saat membuka preview. Di grid sampai 6 kolom (semua tab, bukan hanya Erase) ketuk ceklis = pilih, ketuk media = buka preview tanpa mengubah pilihan; ceklis tampil saat mode select aktif (Erase: selalu, checksAlways). Pindah tab = keluar mode select. Grid rapat (7+ kolom) tidak berubah (ketuk = pilih).
  - StickyChecks (1 kolom) dipotong ke area grid (clipToBounds) supaya tidak menimpa panel atas saat terdorong naik.
  - Undo di preview: goto dikosongkan setelah scroll selesai (sebelumnya mengganti key LaunchedEffect dan membatalkan scroll sendiri), scrollToPage ke media yang di-undo.
  - Video landscape: tombol "Tengah" pindah dari kolom kanan ke kolom kiri paling atas.
- [ ] Cek: Favorit/Album/Erase: Video/Foto saklar; double tap Foto saat Video -> Foto & Video hanya Foto; double tap Video saat Video -> hanya Video; saat keduanya -> semua
- [ ] Cek: Erase: restore semua ada dialog; restore terpilih tidak; tidak ada tombol favorit/salin/potong/bagikan (grid dan preview)
- [ ] Cek: pilih beberapa ceklis, ketuk media -> preview, kembali -> ceklis masih ada; di tab Foto&Video / Favorit / Album juga; erase dari preview lalu kembali
- [ ] Cek: 1 kolom: ceklis tidak menimpa panel atas saat scroll
- [ ] Cek: Undo di preview (tab biasa dan Erase) pindah ke media yang di-undo
- [ ] Cek: video landscape, tombol Tengah ada di kiri paling atas
- Update 14 (belum di-build/dites): (1) Tombol urutan (ikon Sort) dipisah dari menu titik tiga di semua tampilan: Foto/Video (baru: Terbaru, Terlama, Terbesar, Terkecil; disimpan di `mediaSort`), Favorit (baru, `favSort`), isi Album (Nama juga ada), Erase. Menu titik tiga tinggal "Pembatas tanggal" (aktif hanya saat urut tanggal). Ganti urutan = daftar mulai dari atas; viewer mengikuti urutan yang tampil. (2) Lembar thumbnail dibuat dua set (ThumbSheets.kt: SheetSet): `date` (folder `sheets`, cache lama tetap dipakai, ditaruh terbaru ke terlama) dan `size` (folder `sheets_size`, ditaruh terbesar ke terkecil; terkecil = dibaca terbalik). MediaGrid(bySize) memilih set; grid rapat (7-60 kolom) urut ukuran kini mengambil tile dari lembar yang bertetangga, bukan lembar tersebar. Set `size` dibuat setelah set `date` selesai; set yang sedang dilihat dibuat lebih dulu (ThumbSheets.prefer). Teks progres di grid rapat: "Menyiapkan pratinjau ukuran n/total" untuk set ukuran. Urut Nama (hanya isi Album) memakai set tanggal (masih tersebar). Tambahan penyimpanan kira-kira sebesar set tanggal.
- [ ] Cek: tombol sort tampil terpisah dari titik tiga di Foto/Video, Favorit, isi Album, Erase; pilihan terpilih bercentang
- [ ] Cek: urut Terbesar/Terkecil di 20 dan 60 kolom lancar (scroll, cubit); sesudah set ukuran selesai tidak ada tile kosong
- [ ] Cek: buka app pertama kali setelah update: set tanggal lama tidak dibuat ulang, set ukuran dibuat di latar; progres "pratinjau ukuran" tampil bila dilihat sebelum selesai
- [ ] Cek: ganti urutan lalu buka foto di viewer: urutan geser kiri-kanan sama dengan grid
- Update 15 (belum di-build/dites): (1) Fix slider kanan di grid rapat: CoarseScroller memakai onSeek lama (pointerInput(Unit)) sehingga setelah cubit zoom tetap memakai tata letak/jumlah kolom lama; kini lewat rememberUpdatedState. (2) Tombol Foto/Video sama di semua tab (ketuk = hanya itu, ketuk lagi = semua; tanpa ketuk-dua-kali pindah tab). Yang jadi toggle: Favorit / Album / Erase (ketuk tab yang sedang aktif = kembali ke Foto & Video; di dalam album, ketuk Album = ke daftar album dulu). (3) Kolom awal Foto/Video/Favorit/isi Album = 4 dan daftar Album = 4 (Erase tetap 3).
- [ ] Cek: tarik slider kanan di 4, 20, 60 kolom, lalu cubit ganti kolom dan tarik lagi: posisi dan label tanggal sesuai
- [ ] Cek: filter Foto/Video di Favorit, Album, Erase; toggle Favorit/Album/Erase kembali ke Foto & Video
- Update 16 (belum di-build/dites): (1) Ketuk dua kali Foto/Video di luar tab Foto & Video dikembalikan: membuka Foto & Video dengan filter jenis itu (fungsi tombol lain tidak berubah). (2) Pilah bisa jadi pemilih media untuk app lain (Pick.kt, intent-filter di AndroidManifest): GET_CONTENT, OPEN_DOCUMENT, PICK untuk image/*, video/*, */*. Dibaca dari intent: tipe (EXTRA_MIME_TYPES / tipe intent / alamat MediaStore) menyaring daftar media; EXTRA_ALLOW_MULTIPLE + `android.provider.extra.PICK_IMAGES_MAX` menentukan batas (tanpa multiple = 1; multiple tanpa batas = tak terbatas). Di mode ini: mode select selalu aktif dan satu pilihan dipakai bersama tab Foto/Video, Favorit, Album; ketuk media = preview, ceklis = pilih; batas 1 = ceklis baru menggantikan yang lama, batas N = melebihi N ditolak + Toast "Maksimal N file"; tombol Select (biru) = batal, Pilah tertutup, kembali ke app asal (RESULT_CANCELED); tombol bulat besar "Selesai / Kirim n/N" mengirim hasil (data + ClipData, FLAG_GRANT_READ_URI_PERMISSION) lalu menutup Pilah. Tab Erase abu-abu dan tidak bisa diketuk; tombol Swipe, erase, salin, potong, favorit disembunyikan; Back tidak mematikan mode select (Back dari layar utama = batal).
- [ ] Cek: dari app lain (mis. WhatsApp lampirkan, unggah Google Foto/browser) Pilah muncul di daftar pemilih; satu foto / banyak foto; batas maksimal dihormati
- [ ] Cek: batas 1: ceklis lain menggantikan; batas N: Toast saat lewat batas, termasuk seret-pilih dan pilih satu hari
- [ ] Cek: Select biru = batal, kembali ke app asal tanpa hasil; Selesai = hasil sampai di app asal (foto dan video bisa dibuka)
- [ ] Cek: filter jenis (app minta image/* saja) menyembunyikan video; Erase abu-abu; ketuk dua kali Foto/Video di Album/Favorit buka Foto & Video
- Update 17 (belum di-build/dites): fix build Pick.kt: KDoc berisi "image/*" membuka komentar bersarang (Kotlin mengizinkan nested comment) -> "Unclosed comment" dan LocalPick tidak terbaca; kata itu diganti. Fix thumbnail video kedut / blur-tajam bergelombang di 11-18 kolom: daftar video saja (tab Video, atau album/favorit berisi video semua) mengambil tile dari lembar thumbnail yang tersebar di antara foto (satu baris bisa menyentuh belasan lembar), muatan layar melebihi cache dan lembar terus dibuang lalu didekode ulang (sama seperti masalah urut ukuran). Kini ada set lembar khusus video: `videoDate` (folder sheets_video) dan `videoSize` (sheets_video_size); MediaGrid memilih otomatis kalau isi daftar video semua. Cache bitmap set yang tidak tampil dikosongkan (ThumbSheets.prefer). Progres tampil sebagai "pratinjau video n/total" selama set dibuat.
- [ ] Cek: tab Video di 11-18 kolom tidak lagi kedut; scroll cepat dan cubit lancar; tab Foto & Video campuran tetap normal
- [ ] Cek: urut Terbesar/Terkecil di tab Video lancar

- Update 18 (belum di-build/dites): Pilah bisa jadi penampil "Buka dengan" untuk app lain (ACTION_VIEW, scheme content/file/http/https, image/* dan video/*). Sejak update ini app MEMAKAI izin INTERNET (+ usesCleartextTraffic untuk link http) hanya untuk menampilkan dan mengunduh link web yang dibuka dari app lain; klaim "tanpa internet" dicabut dari README. Unduh link web: HttpURLConnection di saveToDownloads (timeout 15/30 dtk, ikut redirect, kode selain 2xx = gagal); nama file dari bagian akhir URL, ekstensi dilengkapi dari tipe MIME. MainActivity memanggil `parseExternalView`; jika cocok, yang tampil hanya `ExternalViewer` (ExternalViewer.kt), bukan App()/galeri, jadi tidak perlu izin media. Isi: bar atas (Kembali, nama file, tombol Download), foto dengan zoom cubit, video dengan ExoPlayer (VideoSurface/VideoControls di Viewer.kt dibuat `internal`). Tombol Download memanggil `saveToDownloads`: menyalin ke folder Download lewat MediaStore.Downloads (RELATIVE_PATH = Download, IS_PENDING, tanpa izin penyimpanan); nama sama diberi akhiran otomatis oleh sistem; ikon berubah jadi progres lalu centang hijau, Toast "Tersimpan di folder Download".
- [ ] Cek: dari Galeri / file manager / WhatsApp pilih "Buka dengan" > Pilah, foto dan video tampil; tombol Download menyimpan ke Download dan muncul di app File
- [ ] Cek: buka link foto dan video web (https, juga http) dari browser lewat "Buka dengan" Pilah; tampil, lalu Download tersimpan di Download; matikan internet = Toast gagal, tidak ada file setengah jadi
- [ ] Cek: unduh dua kali file bernama sama (setelah buka ulang) menghasilkan "nama (1).ext"; Back menutup Pilah dan kembali ke app asal
- Update 19 (belum di-build/dites): intent-filter VIEW kedua untuk link http/https TANPA tipe MIME, dikenali dari ekstensi di path (jpg jpeg png webp gif mp4 mkv webm 3gp mov, huruf kecil dan besar; pathPattern ditulis 3 varian per ekstensi karena pencocok pola Android gagal pada path yang berisi banyak titik). Perlu karena kebanyakan app (pesan, Termux `am start` tanpa -t) mengirim link tanpa tipe, sehingga filter bermime tidak cocok. Tipe dilengkapi `guessMime` dari ekstensi. Chrome sendiri tetap membuka link media di dalam browser. Link tanpa ekstensi (mis. picsum.photos tanpa .jpg) tidak dikenali filter ini.
- [ ] Cek: Termux `am start -a android.intent.action.VIEW -d "https://www.w3schools.com/html/mov_bbb.mp4"` (tanpa -t) memunculkan Pilah di pilihan
- Update 20 (belum di-build/dites): foto di viewer pecah saat di-zoom. Sebab: AsyncImage memuat gambar sebesar area tampilnya (layar), lalu zoom (graphicsLayer) hanya memperbesar bitmap kecil itu. Perbaikan: `FullResImage` (ExternalViewer.kt) = AsyncImage dengan ImageRequest ukuran 4096 x 4096, Scale.FIT, dipakai di FullViewer (hanya foto; gambar pembuka video tetap AsyncImage biasa), Viewer (mode swipe), dan ExternalViewer. Foto lebih besar dari 4096 px tetap diperkecil (batas tekstur GPU / memori); video tidak terpengaruh (ExoPlayer memutar di resolusi aslinya).
- [ ] Cek: foto resolusi tinggi di viewer, zoom 6x tetap tajam; geser cepat antar foto tidak lag / kehabisan memori
- Update 21 (belum di-build/dites): batas foto di ExternalViewer dilonggarkan. `FullResImage(single = true)`: baca ukuran asli (BitmapFactory inJustDecodeBounds), lalu pakai anggaran piksel total 22 MP (SinglePhotoBudgetPx; 22 MP x 4 byte = 88 MB, di bawah batas gambar 100 MB RecordingCanvas) sebagai ganti batas sisi 4096: foto sampai 22 MP tampil di resolusi aslinya, yang lebih besar diperkecil sebatas anggaran (sisi panjang dihitung dari rasio, tidak terpengaruh rotasi EXIF). Foto web: sisi 4608. Dekode gagal -> sisi dibagi dua sampai 1024 (onError). FullViewer dan Viewer tetap sisi 4096 karena banyak halaman dimuat berdekatan. Resolusi di atas 22 MP butuh dekode per wilayah (BitmapRegionDecoder), belum ada.
- [ ] Cek: foto 12 MP dan 50 MP dari kamera di Buka dengan > Pilah, zoom 6x; foto panorama sangat lebar tidak crash

- Update 22 (belum di-build/dites): (1) Kedut tipis di 11-18 kolom (terutama tab Album): lembar thumbnail disusun menurut SELURUH media, jadi daftar bagian (isi album, favorit, foto saja) mengambil tile dari lembar yang berjauhan; satu baris menyentuh banyak lembar, cache terbuang dan didekode ulang terus (sama dengan masalah video saja di update 17). CoarseGrid.isScattered membandingkan jumlah lembar per baris dengan daftar utuh; kalau tersebar (sampai DirectScatterCols = 24 kolom) tile diambil langsung dari ThumbCache seperti jalur tile besar, tanpa menyiapkan lembar. Perhitungan ukuran sel (CoarseLayout) sudah bilangan bulat dan sama di semua tab, tidak diubah. (2) Grid biasa (1-6 kolom) memakai Thumb(sharp = true): thumbnail sistem kecil jadi placeholder, lalu dibaca dari file asli (ImageDecoder / MediaMetadataRetriever.getScaledFrameAtTime) sebesar kotak di layar, tidak lebih; cache terpisah (kunci "#s"), sharpGate 2 sekaligus, satu bitmap maksimal sepertiga cache, gagal = jatuh ke thumbnail sistem. (3) Kedipan penanda di 1-6 kolom memakai pola yang sama dengan 7-12 kolom (markBlinkVisible, MarkTotalMs di CoarseGrid.kt): tiga kali nyala-mati 200 ms, garis putih tebal dengan tepi hitam. 13+ kolom tetap X + lingkaran. (4) Tahan satu media lalu geser tanpa mengangkat jari = mulai select dan langsung seret-pilih (grid biasa dan grid rapat; DragSelect.kt). Menu titik tiga (Foto/Video dan isi Album): "Gaya seret-pilih" = Mode kotak atau Mode urut tanggal (rentang dari media yang ditahan sampai media di bawah jari); berlaku juga untuk geser kiri-kanan di mode select. Disimpan di SharedPreferences "ui_prefs". (5) Media terpilih di 7+ kolom: biru transparan (0x662196F3), bukan putih.
- [ ] Cek: tab Album, Favorit, Foto saja di 11-18 kolom tidak kedut; scroll cepat dan cubit lancar; memori tidak membengkak
- [ ] Cek: 1, 2, 4, 6 kolom tajam (foto dan video, foto portrait dan panorama); scroll cepat tidak lag / OOM; video terotasi tidak miring
- [ ] Cek: tombol cari media (LocateAll / LocateFolder) di 4 kolom: kedipan putih jelas, tiga kali; 7-12 kolom sama; 13+ tetap X
- [ ] Cek: tahan lalu geser di 4 dan 20 kolom (mode kotak dan urut tanggal), geser ke tepi atas / bawah menggulir, tahan di media terpilih = melepas, tahan di media erase tidak tercampur
- [ ] Cek: ketuk biasa tetap membuka, scroll vertikal tidak memicu select, cubit zoom tidak terganggu
- [ ] Cek: menu Favorit dan Erase belum punya "Gaya seret-pilih" (tambahkan DragStyleMenuItems { menu = false } di menunya)

- Update 23 (belum dites menyeluruh): Pilah Viewer. `RemoteActivity` (ikon launcher kedua, proses `:viewer`), `Remote.kt` (HTTP, daftar, thumbnail, preview, trash, favorit, upload), `RemoteProvider.kt` (content://<paket>.remote, baca per potongan lewat ProxyFileDescriptor), `RemoteTransfer.kt` (salin / pindah HP <-> laptop). Server: `server/pilah_server.py` (/list /status /thumb /preview /file /trash /restore /delete /paste /fav /upload; header X-Pin). Simpanan terpisah: prefs berakhiran `_remote`, lembar mini `_remote2`, cache `remote_thumbs2` dan `remote_preview` (300 MB).
- Pelajaran: awalan `File.createTempFile` minimal 3 huruf (dulu membuat semua thumbnail Viewer gagal). Grid Viewer tidak boleh mendekode file asli. Kegagalan thumbnail Viewer jangan dicatat permanen di lembar mini. Halaman pager harus `clipToBounds` supaya foto yang di-zoom tidak menimpa halaman lain.
- Update 24 (belum dites menyeluruh): tap tepi kiri / kanan (1/4 layar) di FullViewer, zoom terbawa antar foto, beyondViewportPageCount 2 (1 saat zoom), favorit terkunci dari Erase (App.update dan request), slider nama album (AlbumSlider di Gallery.kt).
- [ ] Cek: tap tepi saat zoom; memori saat zoom foto besar; slider album vs gestur kembali Android
- [ ] Cek: Viewer lewat WiFi dan USB, restore dari .trash, salin / pindah dua arah, video panjang
- Update 25 (belum di-build/dites): optimasi Viewer. Foto yang sedang dilihat didahulukan (Remote.setFocus / waitTurn), antrean preview bisa dibatalkan (runInterruptible), trash optimistis, ulang otomatis untuk trash / restore / hapus / favorit, /list dikompres gzip.
- Belum: file RAW (NEF/ARW/DNG) belum ikut dipindai; baca-duluan untuk video di RemoteProvider.
- Update 26 (belum di-build/dites): progres transfer (Transfer.kt), potong video (Trim.kt; HP: MediaMuxer, laptop: /trim dan /trimfile dengan ffmpeg), bar tipis saat foto belum tajam.
- Update 27 (belum di-build/dites), dari ANALISIS_PERBAIKAN.md: 2.1-2.5 (penanda), 3.2, 3.5 (satu ExoPlayer), 4.1 (TileSource hanya halaman aktif saat zoom), 4.5, warm ±8, 6.3 (VIBRATE).
- Belum: 3.1, 3.3, 4.2-4.4, 5.1-5.6, 6.1, 6.2, cache bitmap terpadu (puncak memori saat CoarseGrid).
- Update 28 (belum di-build/dites): saat zoom, TileSource aktif untuk halaman tampil dan 1 tetangga di tiap sisi.
- Update 29 (belum di-build/dites): pencarian penanda mengikuti perubahan daftar sel; PELACAK SEMENTARA trace() (toast + log PilahMark) di Gallery, CoarseGrid, onLocate. Hapus setelah penyebab nyasar ketemu.
- Update 30 (belum di-build/dites): PERBAIKAN nyasar. Saat daftar viewer ditukar ke daftar burst terlipat, pager bertahan di nomor halaman lama (selisih = jumlah foto burst yang terlipat), ~0,6-0,9 dtk setelah dibuka. Sekarang PagerState dibuat dengan remember biasa + cek ulang berdasarkan key. Toast pelacak dimatikan.
