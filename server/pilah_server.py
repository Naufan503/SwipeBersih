#!/usr/bin/env python3
"""Server Pilah Viewer. Pakai: python pilah_server.py E:\\   (butuh: pip install pillow)"""
import gzip, hashlib, io, json, mimetypes, os, secrets, shutil, socket, subprocess, sys, tempfile, threading, time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from PIL import Image, ImageOps

PHOTO = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif"}
VIDEO = {".mp4", ".mkv", ".mov", ".webm", ".3gp", ".avi"}
SKIP = {"system volume information", "$recycle.bin"}
try:
    from pillow_heif import register_heif_opener
    register_heif_opener()
except ImportError:
    pass


def explain(e):
    """Pesan pendek dan solusinya untuk error SD card."""
    code = getattr(e, "winerror", None)
    if code == 19:
        return "SD card terkunci (write protected). Geser saklar LOCK di adaptor, lalu pasang lagi."
    if code == 5 or isinstance(e, PermissionError):
        return "Akses ke SD card ditolak. Tutup program lain yang memakai file itu, atau cek izin folder."
    if code in (2, 3, 15, 21) or isinstance(e, FileNotFoundError):
        return "SD card tidak terbaca. Cabut lalu pasang lagi, dan cek huruf drive di File Explorer."
    if code in (23, 1117, 1392) or e.errno == 5:
        return "SD card gagal dibaca (kartu atau reader bermasalah). Coba reader lain dan segera salin datanya."
    return f"SD card bermasalah: {e.strerror or e}"


class Library:
    def __init__(self, root):
        self.root = Path(root).resolve()
        self.data = self.root / ".pilah"
        self.thumbs = self.data / "thumbs"
        self.thumbs.mkdir(parents=True, exist_ok=True)
        self.items = {}
        self.meta = {}
        self.lock = threading.Lock()
        self.worker = None
        self.progress = (0, 0)
        self.favs = set(self._load("fav.json", []))
        self.pin = self._load("pin.json", None)
        if not self.pin:
            self.pin = f"{secrets.randbelow(10**6):06d}"
            self._save("pin.json", self.pin)

    def _load(self, name, default):
        try:
            return json.loads((self.data / name).read_text("utf-8"))
        except (OSError, ValueError):
            return default

    def _save(self, name, value):
        tmp = self.data / (name + ".tmp")
        tmp.write_text(json.dumps(value), "utf-8")
        os.replace(tmp, self.data / name)

    def _info(self, path, st, video):
        """(lebar, tinggi, tanggal ms, durasi ms)"""
        w = h = dur = 0
        date = int(st.st_mtime * 1000)
        try:
            if video:
                if shutil.which("ffprobe"):
                    out = json.loads(subprocess.run(
                        ["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                         "format=duration:stream=width,height:stream_side_data=rotation", "-of", "json", str(path)],
                        capture_output=True, text=True, timeout=20).stdout)
                    dur = int(float(out["format"]["duration"]) * 1000)
                    stream = out["streams"][0]
                    w, h = stream["width"], stream["height"]
                    if any(abs(x.get("rotation", 0)) == 90 for x in stream.get("side_data_list", [])):
                        w, h = h, w
            else:
                with Image.open(path) as im:
                    w, h = im.size
                    exif = im.getexif()
                    if exif.get(274) in (5, 6, 7, 8):
                        w, h = h, w
                    taken = exif.get_ifd(0x8769).get(36867)
                    if taken:
                        date = int(datetime.strptime(taken, "%Y:%m:%d %H:%M:%S").timestamp() * 1000)
        except Exception:
            pass
        return w, h, date, dur

    def free(self, target):
        """Nama yang belum dipakai, supaya tidak pernah menimpa file."""
        stem, suffix, n = target.stem, target.suffix, 1
        while target.exists():
            target = target.with_name(f"{stem} ({n}){suffix}")
            n += 1
        return target

    def folder(self, rel):
        parts = [p for p in rel.replace("\\", "/").split("/") if p]
        if any(p.startswith(".") or ":" in p for p in parts):
            raise ValueError("folder tidak valid")
        path = self.root.joinpath(*parts)
        path.resolve().relative_to(self.root)
        path.mkdir(parents=True, exist_ok=True)
        return path

    def scan(self):
        os.listdir(self.root)  # os.walk diam saja kalau SD card dicabut
        with self.lock:
            items, out = {}, []
            def both():
                yield from os.walk(self.root)
                yield from os.walk(self.root / ".trash")
            for base, dirs, files in both():
                dirs[:] = [d for d in dirs if not d.startswith(".") and d.lower() not in SKIP]
                for name in files:
                    ext = os.path.splitext(name)[1].lower()
                    if name.startswith(".") or ext not in PHOTO | VIDEO:
                        continue
                    path = Path(base) / name
                    try:
                        if path.is_symlink():
                            continue
                        st = path.stat()
                    except OSError:
                        continue
                    rel = path.relative_to(self.root).as_posix()
                    ident = int(hashlib.sha1(rel.encode("utf-8", "surrogatepass")).hexdigest()[:13], 16)
                    video = ext in VIDEO
                    sig = (rel, st.st_size, st.st_mtime_ns)
                    if sig not in self.meta:
                        self.meta[sig] = self._info(path, st, video)
                    w, h, date, dur = self.meta[sig]
                    items[ident] = (rel, st.st_size, st.st_mtime_ns)
                    trashed = rel.startswith(".trash/")
                    if trashed:
                        rel = rel[len(".trash/"):]
                    folder = rel.rsplit("/", 2)[-2] if "/" in rel else self.root.name or "SD Card"
                    out.append({
                        "id": ident, "video": video, "name": name, "folder": folder,
                        "relPath": rel.rsplit("/", 1)[0] + "/" if "/" in rel else "",
                        "size": st.st_size, "date": date, "width": w, "height": h, "duration": dur,
                        "mime": mimetypes.guess_type(name)[0] or ("video/mp4" if video else "image/jpeg"),
                        "fav": rel in self.favs, "trashed": trashed,
                    })
            self.items = items
        self.prepare([o["id"] for o in sorted(out, key=lambda o: -o["date"])])
        return out

    def prepare(self, ids):
        """Buat thumbnail di latar belakang, terbaru dulu, supaya grid HP tidak menunggu."""
        if self.worker and self.worker.is_alive():
            return

        def one(ident):
            try:
                self.thumb(ident, 384)
            except Exception:
                pass

        self.progress = (0, len(ids))

        def run():
            with ThreadPoolExecutor(2) as pool:
                for n, _ in enumerate(pool.map(one, ids), 1):
                    self.progress = (n, len(ids))
                    if n % 100 == 0 or n == len(ids):
                        print(f"Thumbnail siap: {n}/{len(ids)}")

        self.worker = threading.Thread(target=run, daemon=True)
        self.worker.start()

    def path(self, ident):
        return self.root / self.items[ident][0]

    def thumb(self, ident, size):
        rel, length, mtime = self.items[ident]
        size = 384 if size <= 384 else 768
        key = hashlib.sha1(f"{rel}|{length}|{mtime}|{size}".encode("utf-8", "surrogatepass")).hexdigest()
        target = self.thumbs / f"{key}.jpg"
        if not target.exists():
            source = self.root / rel
            if source.suffix.lower() in VIDEO:
                if not shutil.which("ffmpeg"):
                    return None
                frame = subprocess.run(
                    ["ffmpeg", "-v", "error", "-ss", "0.5", "-i", str(source), "-frames:v", "1",
                     "-f", "image2pipe", "-vcodec", "png", "-"], capture_output=True, timeout=30).stdout
                source = io.BytesIO(frame)
            with Image.open(source) as im:
                im.draft("RGB", (size * 2, size * 2))
                im = ImageOps.exif_transpose(im)
                # sisi pendek = size supaya crop persegi tetap tajam
                scale = min(1.0, size / min(im.size))
                im = im.resize((max(1, round(im.width * scale)), max(1, round(im.height * scale))))
                tmp = target.with_suffix(f".{threading.get_ident()}.tmp")
                im.convert("RGB").save(tmp, "JPEG", quality=82)
                try:
                    os.replace(tmp, target)
                except PermissionError:
                    # Windows: thread lain sudah membuat file yang sama dan sedang dibaca
                    tmp.unlink(missing_ok=True)
                    if not target.exists():
                        raise
        return target

    def preview(self, ident, width, height):
        """JPEG seukuran layar HP, disimpan di folder temp laptop (bukan di SD card)."""
        rel, length, mtime = self.items[ident]
        width, height = min(max(width, 320), 4096), min(max(height, 320), 4096)
        key = hashlib.sha1(f"{self.root}|{rel}|{length}|{mtime}|{width}x{height}".encode("utf-8", "surrogatepass")).hexdigest()
        folder = Path(tempfile.gettempdir()) / "pilah_preview"
        folder.mkdir(exist_ok=True)
        target = folder / f"{key}.jpg"
        if not target.exists():
            with Image.open(self.root / rel) as im:
                side = max(width, height)
                im.draft("RGB", (side, side))
                icc = im.info.get("icc_profile")
                im = ImageOps.exif_transpose(im)
                im.thumbnail((width, height), Image.LANCZOS)
                tmp = target.with_suffix(f".{threading.get_ident()}.tmp")
                im.convert("RGB").save(tmp, "JPEG", quality=88, icc_profile=icc)
            try:
                os.replace(tmp, target)
            except PermissionError:
                tmp.unlink(missing_ok=True)
                if not target.exists():
                    raise
        return target

    def cut(self, ident, start, end, target):
        """Potong video tanpa encode ulang."""
        if not shutil.which("ffmpeg"):
            raise RuntimeError("ffmpeg belum terpasang di laptop (winget install ffmpeg), lalu jalankan ulang server.")
        source = self.path(ident)
        if source.suffix.lower() not in VIDEO or not 0 <= start < end:
            raise ValueError("rentang tidak valid")
        run = subprocess.run(
            ["ffmpeg", "-v", "error", "-y", "-ss", f"{start:.3f}", "-i", str(source), "-t", f"{end - start:.3f}",
             "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-map_metadata", "0",
             "-avoid_negative_ts", "make_zero", str(target)], capture_output=True)
        if run.returncode != 0:
            Path(target).unlink(missing_ok=True)
            raise RuntimeError("ffmpeg gagal memotong video ini")

    def set_fav(self, ids, on):
        with self.lock:
            for i in ids:
                if i in self.items:
                    (self.favs.add if on else self.favs.discard)(self.items[i][0])
            self._save("fav.json", sorted(self.favs))

    def trash(self, ids):
        done = []
        with self.lock:
            for i in ids:
                if i not in self.items or self.items[i][0].startswith(".trash/"):
                    continue
                rel = self.items[i][0]
                target = self.root / ".trash" / rel
                try:
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target = self.free(target)
                    os.rename(self.root / rel, target)
                except OSError as e:
                    print("Gagal pindah ke .trash:", rel, e)
                    continue
                del self.items[i]
                self.favs.discard(rel)
                done.append(i)
            self._save("fav.json", sorted(self.favs))
        return done

    def restore(self, ids):
        done = []
        with self.lock:
            for i in ids:
                rel = self.items.get(i, ("",))[0]
                if not rel.startswith(".trash/"):
                    continue
                target = self.root / rel[len(".trash/"):]
                try:
                    target.parent.mkdir(parents=True, exist_ok=True)
                    os.rename(self.root / rel, self.free(target))
                except OSError as e:
                    print("Gagal mengembalikan:", rel, e)
                    continue
                del self.items[i]
                done.append(i)
        return done

    def delete(self, ids):
        """Hapus permanen, hanya untuk media yang sudah ada di .trash."""
        done = []
        with self.lock:
            for i in ids:
                rel = self.items.get(i, ("",))[0]
                if not rel.startswith(".trash/"):
                    continue
                try:
                    os.remove(self.root / rel)
                except OSError as e:
                    print("Gagal menghapus:", rel, e)
                    continue
                del self.items[i]
                done.append(i)
        return done

    def paste(self, ids, folder, cut):
        done = []
        with self.lock:
            dest = self.folder(folder)
            for i in ids:
                rel = self.items.get(i, ("",))[0]
                if not rel or rel.startswith(".trash/"):
                    continue
                source = self.root / rel
                if cut and source.parent == dest:
                    continue
                try:
                    target = self.free(dest / source.name)
                    if cut:
                        os.rename(source, target)
                        del self.items[i]
                        if rel in self.favs:
                            self.favs.discard(rel)
                            self.favs.add(target.relative_to(self.root).as_posix())
                    else:
                        shutil.copy2(source, target)
                    done.append(i)
                except OSError as e:
                    print("Gagal salin/pindah:", rel, e)
            self._save("fav.json", sorted(self.favs))
        return done


def make_handler(lib):
    failures = {}

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = 60

        def log_message(self, *args):
            pass

        def reply(self, code, body=b"", mime="application/json"):
            self.send_response(code)
            self.send_header("Content-Type", mime)
            # daftar ribuan file menyusut jauh; Android membuka gzip otomatis
            if mime == "application/json" and len(body) > 4096 and "gzip" in self.headers.get("Accept-Encoding", ""):
                body = gzip.compress(body, 5)
                self.send_header("Content-Encoding", "gzip")
            self.send_header("Content-Length", str(len(body)))
            if code >= 400:
                self.send_header("Connection", "close")
                self.close_connection = True
            self.end_headers()
            self.wfile.write(body)

        def allowed(self):
            ip = self.client_address[0]
            count, since = failures.get(ip, (0, 0))
            if count >= 5 and time.time() - since < 60:
                self.reply(429)
                return False
            if secrets.compare_digest(self.headers.get("X-Pin", "").encode(), lib.pin.encode()):
                failures.pop(ip, None)
                return True
            failures[ip] = (count + 1, time.time())
            self.reply(401)
            return False

        def do_GET(self):
            if not self.allowed():
                return
            url = urlparse(self.path)
            parts = url.path.strip("/").split("/")
            try:
                if parts == ["status"]:
                    os.listdir(lib.root)
                    done, total = lib.progress
                    self.reply(200, json.dumps({"done": done, "total": total}).encode())
                elif parts == ["list"]:
                    body = {"name": lib.root.name or str(lib.root), "items": lib.scan()}
                    self.reply(200, json.dumps(body).encode())
                elif parts[0] == "thumb":
                    size = int(parse_qs(url.query).get("s", ["384"])[0])
                    target = lib.thumb(int(parts[1]), size)
                    if target is None:
                        self.reply(404)
                    else:
                        self.reply(200, target.read_bytes(), "image/jpeg")
                elif parts[0] == "preview":
                    q = parse_qs(url.query)
                    target = lib.preview(int(parts[1]), int(q["w"][0]), int(q["h"][0]))
                    self.reply(200, target.read_bytes(), "image/jpeg")
                elif parts[0] == "trimfile":
                    q = parse_qs(url.query)
                    ident = int(parts[1])
                    with tempfile.TemporaryDirectory() as folder:
                        target = Path(folder) / ("potong" + lib.path(ident).suffix)
                        try:
                            lib.cut(ident, float(q["s"][0]), float(q["e"][0]), target)
                        except RuntimeError as e:
                            return self.reply(503, json.dumps({"error": str(e)}).encode())
                        self.send_file(target)
                elif parts[0] == "file":
                    self.send_file(lib.path(int(parts[1])))
                else:
                    self.reply(404)
            except (BrokenPipeError, ConnectionError):
                self.close_connection = True
            except (KeyError, ValueError, IndexError):
                self.reply(404)
            except OSError as e:
                if isinstance(e, FileNotFoundError) and lib.root.is_dir():
                    return self.reply(404)
                print(explain(e))
                self.reply(503, json.dumps({"error": explain(e)}).encode())
            except Exception as e:
                print("Error:", self.path, e)
                self.reply(500)

        def send_file(self, path):
            size = path.stat().st_size
            start, end = 0, size - 1
            rng = self.headers.get("Range", "")
            if rng.startswith("bytes="):
                a, b = rng[6:].split("-", 1)
                start = int(a)
                end = min(int(b) if b else end, end)
                if start > end:
                    return self.reply(416)
            with open(path, "rb") as f:
                self.send_response(206 if rng else 200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(end - start + 1))
                if rng:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
                self.end_headers()
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(left, 1 << 16))
                    if not chunk:
                        self.close_connection = True
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)

        def upload(self, query):
            q = {k: v[0] for k, v in parse_qs(query).items()}
            name = os.path.basename(q.get("name", "").replace("\\", "/"))
            if not name or name.startswith(".") or ":" in name or os.path.splitext(name)[1].lower() not in PHOTO | VIDEO:
                raise ValueError("nama file ditolak")
            left = int(self.headers["Content-Length"])
            dest = lib.folder(q.get("folder", "Dari HP"))
            tmp = lib.data / f"upload-{threading.get_ident()}.tmp"
            try:
                with open(tmp, "wb") as out:
                    while left > 0:
                        chunk = self.rfile.read(min(left, 1 << 16))
                        if not chunk:
                            raise ConnectionError("upload terputus")
                        out.write(chunk)
                        left -= len(chunk)
                date = int(q.get("date", "0"))
                if date > 0:
                    os.utime(tmp, (date / 1000, date / 1000))
                with lib.lock:
                    os.rename(tmp, lib.free(dest / name))
            finally:
                tmp.unlink(missing_ok=True)
            self.reply(200, b"{}")

        def do_POST(self):
            if not self.allowed():
                return
            try:
                url = urlparse(self.path)
                if url.path == "/upload":
                    return self.upload(url.query)
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                ids = [int(i) for i in body["ids"]]
                if self.path in ("/trash", "/restore", "/delete"):
                    action = getattr(lib, self.path[1:])
                    self.reply(200, json.dumps({"done": action(ids)}).encode())
                elif self.path == "/trim":
                    source = lib.path(ids[0])
                    target = lib.free(source.with_name(f"{source.stem}_potong{source.suffix}"))
                    try:
                        lib.cut(ids[0], float(body["start"]), float(body["end"]), target)
                    except RuntimeError as e:
                        return self.reply(503, json.dumps({"error": str(e)}).encode())
                    self.reply(200, b"{}")
                elif self.path == "/paste":
                    done = lib.paste(ids, str(body["folder"]), bool(body["cut"]))
                    self.reply(200, json.dumps({"done": done}).encode())
                elif self.path == "/fav":
                    lib.set_fav(ids, bool(body["on"]))
                    self.reply(200, b"{}")
                else:
                    self.reply(404)
            except (KeyError, ValueError, TypeError):
                self.reply(400)
            except OSError as e:
                print("Error:", self.path, e)
                self.close_connection = True

    return Handler


def main():
    if len(sys.argv) < 2 or not os.path.isdir(sys.argv[1]):
        sys.exit("Pakai: python pilah_server.py <folder SD card>   contoh: python pilah_server.py E:\\")
    try:
        lib = Library(sys.argv[1])
    except OSError as e:
        sys.exit(explain(e))
    port = int(sys.argv[2]) if len(sys.argv) > 2 else 8765
    server = ThreadingHTTPServer(("0.0.0.0", port), make_handler(lib))
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.255.255", 1))
        ip = s.getsockname()[0]
    except OSError:
        ip = "(cek lewat ipconfig)"
    finally:
        s.close()
    print(f"Membagikan: {lib.root}\nAlamat : {ip}:{port}\nPIN    : {lib.pin}\nCtrl+C untuk berhenti.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
