# SwipeBersih (Android 11 ke atas)

Aplikasi open source untuk membersihkan foto dan video dengan swipe. File baru terhapus setelah dikonfirmasi. Lisensi MIT.

Hapus permanen tidak bisa dibatalkan, gunakan dengan hati-hati.

## Build dengan Android Studio
1. Ekstrak ZIP, lalu Open folder SwipeBersih.
2. Tunggu Gradle Sync (butuh internet).
3. Build > Build APK(s). Hasil: app/build/outputs/apk/debug/app-debug.apk

## Build tanpa PC kuat (GitHub Actions)
1. Buat repository, upload isi folder ini termasuk folder .github.
2. Buka tab Actions > Build APK > Run workflow.
3. Unduh artifact SwipeBersih-apk, ekstrak, pasang APK-nya.

## Cara pakai
- Geser kiri = Erase, geser kanan = Keep.
- Ikon panah dua arah memindah tombol ke kiri/kanan.
- Cubit dua jari = zoom, kembali sendiri 3 detik setelah jari dilepas.
- Tombol Erase di atas: restore atau hapus permanen.
