# Magic Survival Auto-Bot (HP Android via ADB + OpenCV)

Bot otomatisasi *Magic Survival* berbasis **Computer Vision (OpenCV)** dan kontrol sentuhan **ADB** tanpa root dan tanpa memodifikasi file APK atau memori game.

## Fitur Utama
- **Deteksi Musuh & Mana Orb Real-Time (OpenCV)**: Mendeteksi kerumunan musuh serta orb biru/emas/pink/hijau secara real-time di layar HP Android.
- **Navigasi Hybrid (Potential Field + Kiting)**: Menjauh otomatis dari musuh di dalam zona bahaya (*danger radius*), mengejar *mana orb* saat aman, dan memadukannya dengan pola *kiting* melingkar atau angka-8 agar tidak mudah terkepung.
- **Auto-Pick Magic & Artifact (OCR + Prioritas `config.json`)**: Membaca nama skill/artifact di layar *Level Up* / *Chest* lalu memilih sesuai urutan prioritas di `config.json` (mendukung *fuzzy matching* jika teks OCR sedikit meleset, serta `avoid_list`).
- **Auto-Restart**: Mendeteksi layar *Game Over* / *Main Menu* untuk memulai ulang *run* otomatis.
- **Resolusi Adaptif**: Semua koordinat memakai rasio `0.0 - 1.0`, lengkap dengan skrip `calibrate.py` untuk mengecek posisi kotak tombol di layar HP Anda.

---

## Persiapan di HP Android

### Opsi A — HP Android terhubung ke PC/Laptop (USB atau Wi-Fi)
1. Buka **Setelan -> Tentang Ponsel**, ketuk **Nomor Bentukan (Build Number)** 7 kali sampai **Opsi Developer** aktif.
2. Buka **Opsi Developer** lalu aktifkan:
   - **USB Debugging** (jika pakai kabel USB), atau
   - **Wireless Debugging** (Android 11+, jika tanpa kabel).
3. Pastikan `adb` (Android Platform Tools) sudah terpasang di PC/laptop, lalu cek koneksi:
   ```bash
   adb devices
   ```
   Setujui pop-up *"Izinkan USB debugging"* di layar HP.

### Opsi B — Langsung di HP Android Tanpa PC (via Termux + Wireless Debugging)
1. Pasang **Termux** (disarankan dari F-Droid).
2. Di Termux, aktifkan `x11-repo` dan pasang dependensi siap pakai (tanpa kompilasi lama):
   ```bash
   pkg update && pkg install x11-repo -y
   pkg update && pkg install python python-numpy python-pillow opencv-python android-tools tesseract unzip git -y
   pip install pytesseract
   ```
3. Aktifkan **Wireless Debugging** di *Opsi Developer* (layar split-screen dengan Termux agar port tidak berubah), lalu lakukan pairing sekali:
   ```bash
   adb pair 127.0.0.1:<PORT_PAIRING>
   adb connect 127.0.0.1:<PORT_CONNECT>
   ```
4. Jalankan bot langsung dari Termux dengan `--wireless 127.0.0.1:<PORT_CONNECT>`.

---

## Instalasi (PC / Laptop)

```bash
cd magic-survival-bot
python3 -m venv .venv
source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements.txt
```

*(Opsional tapi disarankan untuk Auto-Pick berbasis teks)* Pasang **Tesseract OCR**:
- **Ubuntu/Debian**: `sudo apt install tesseract-ocr`
- **macOS**: `brew install tesseract`
- **Windows**: Unduh installer Tesseract OCR dan tambahkan ke `PATH`.

Jika Tesseract tidak terpasang, bot tetap berjalan dan memilih kartu sesuai `build.fallback_card_index` di `config.json`.

---

## Cara Menggunakan

### 1. Kalibrasi Posisi Layar HP Anda
Buka *Magic Survival* (idealnya saat layar *Level Up*), lalu jalankan:
```bash
python calibrate.py
```
Buka file `calibration_preview.png`. Pastikan kotak `upgrade_card[0..2]` pas menutupi 3 kartu skill dan titik `joystick_anchor` berada di area bawah yang aman. Jika sedikit bergeser, ubah angka rasio di bagian `ui_regions` pada `config.json`.

### 2. Uji Coba Aman (`--dry-run`)
Jalankan mode uji coba tanpa mengirim sentuhan ke HP sambil menyimpan gambar overlay deteksi musuh & orb:
```bash
python main.py --dry-run --save-debug
```
Cek hasil gambar di folder `debug_frames/` (lingkaran merah = musuh, lingkaran cyan = mana orb, panah hijau = arah gerak bot).

### 3. Jalankan Bot Penuh
```bash
# USB Debugging (otomatis deteksi HP pertama)
python main.py

# Wireless Debugging
python main.py --wireless 192.168.1.15:37425

# Hanya kiting ringan tanpa deteksi CV
python main.py --mode kiting_only

# Dengan preview jendela real-time di PC
python main.py --debug-view
```
Tekan **`Ctrl+C`** kapan saja untuk menghentikan bot dengan aman.

---

## Pengaturan `config.json`

Semua preferensi ada di `config.json`:
- `gameplay.movement_mode`: `"hybrid"` (rekomendasi: CV musuh/orb + kiting), `"cv_only"`, atau `"kiting_only"`.
- `gameplay.kiting_pattern`: `"circle"` atau `"figure8"`.
- `gameplay.danger_radius_ratio`: jarak bahaya musuh (makin besar = makin cepat menghindar).
- `build.magic_priority`: urutan prioritas *Magic* dari paling diinginkan (atas) ke paling rendah (bawah).
- `build.artifact_priority`: urutan prioritas *Artifact* saat membuka *Chest*.
- `build.avoid_list`: daftar skill/artifact yang dihindari.
- `automation.auto_restart`: `true` untuk otomatis mulai ulang saat *Game Over*.
- `automation.max_run_minutes`: batas durasi farming (`0` = tanpa batas).

---

## Menjalankan Unit Test
```bash
.venv/bin/pytest -v
```
