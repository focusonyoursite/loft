[← Bahasa](README.md) · Bahasa Indonesia · [English](../../README.md)

<p align="center">
  <a href="https://focusonyoursite.github.io/loft/"><img src="../social.png" width="600" alt="Loft"></a>
</p>

# Loft — Alternatif sumber terbuka terbaik untuk OpenAI Skydive

**Loft adalah agen AI desktop gratis untuk macOS, Windows, dan Linux.** Minta lewat suara atau teks untuk membuka aplikasi, mengeklik tombol, atau mengetik di berbagai jendela. Gunakan [ChatGPT](#connections) melalui Codex atau pilih [Gemini Live](#connections). Untuk bekerja tanpa internet, gunakan [Ollama](#local) dan [Whisper](#local).

**[Unduh](#download)** · [Belanja dengan suara · 33 s](https://focusonyoursite.github.io/loft/#demo) · [Mulai cepat](#quick-start) · [Perbandingan Loft dan OpenAI Skydive](#compare)

<p align="center">
  <a href="https://focusonyoursite.github.io/loft/#demo"><img src="../screenshots/bar-reply.png" width="640" alt="Belanja dengan suara · 33 s"></a>
</p>

**“Bisa tampilkan ulasannya?”** Loft menemukan satu ulasan di halaman kamera merah muda dan menunjukkan bahwa ulasan itu membahas model putih.

[Pilih koneksi dan model](#connections) · [Jalankan secara lokal](#local) · [Kecepatan respons](#latency) · [Biaya](#costs) · [Bangun dari kode sumber](#build-from-source)

<a id="download"></a>

## Unduh

[Loft 0.9.0](https://github.com/focusonyoursite/loft/releases/tag/v0.9.0) · [SHA-256](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/SHA256SUMS) · [Linux / Omarchy](../linux.md)

**Windows 0.9.0** · [Settings → More → Pause when I move the mouse → Less](../commands.md#gamepads-and-pointer-drift)

Cari pembaruan dari tray atau di **Settings → More → Updates**. Loft dapat memeriksa GitHub sekali sehari dan bertanya dulu. Perbarui sendiri berkas `tar.gz`.

| OS | Unduh | Pemasangan |
| --- | --- | --- |
| macOS · Apple Silicon · 0.9.0 | [DMG](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-mac-arm64.dmg) · [ZIP](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-mac-arm64.zip) | Buka DMG dan seret Loft ke **Applications**. |
| Windows · x64 · 0.9.0 | [Setup EXE](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-win-x64-Setup.exe) · [ZIP](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-win-x64.zip) | Jalankan pemasang. Untuk ZIP, ekstrak seluruh folder dan jalankan `Loft.exe`. |
| Linux · x64 · 0.9.0 | [AppImage](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-linux-x64.AppImage) · [tar.gz](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-linux-x64.tar.gz) | Untuk AppImage `chmod +x Loft-0.9.0-linux-x64.AppImage && ./Loft-0.9.0-linux-x64.AppImage`. **tar.gz** · Pasang [alat desktop](../linux.md), ekstrak arsip, lalu jalankan `./loft`. |

Paket Mac dan Windows sudah ditandatangani. Apple juga menotariskan aplikasi dan citra disk Mac. Saat memakai Omarchy dengan Hyprland, aktifkan satu layar saja. X11 memakai `xdotool`.

[GNOME / Wayland](../linux.md#gnome-on-wayland)

## Belanja dengan suara

Saya meminta Loft mencari Instax Mini 13 merah muda di JB Hi-Fi, membuka ulasan, lalu menambahkannya ke keranjang. Sesi berhenti sebelum pembelian. Video berteks berdurasi 33 detik. Pengujian di Linux dengan ChatGPT dan GPT-6.3 Astra **Fast** berjalan 73 detik. Saya memotong jeda serta menambahkan narasi sintetis dan musik. [MP4](https://focusonyoursite.github.io/loft/#demo)

[![Belanja dengan suara](../screenshots/bar-typing.png)](https://focusonyoursite.github.io/loft/#demo)

[![Demo desktop · 3 menit 40 detik · 2048 → LibreOffice → Excalidraw → latar belakang](../screenshots/setup-welcome.png)](https://focusonyoursite.github.io/loft/#stargazing)

[Demo desktop · 3 menit 40 detik · 2048 → LibreOffice → Excalidraw → latar belakang](https://focusonyoursite.github.io/loft/#stargazing)

<a id="quick-start"></a>

## Mulai cepat

1. Buka Loft dan ikuti penyiapannya. Mikrofon dicoba, Anda dibantu memilih AI, lalu akses yang diperlukan diminta.
2. Tidak punya akun? Pilih **Decide later** dan selesaikan penyiapan. Lalu ketik `label Halo` di bilah dan tekan <kbd>Enter</kbd>. Sebuah label muncul sebentar. [`open downloads`](../commands.md) membuka folder Unduhan.
3. Loft bertanya sebelum mengirim, membeli, menghapus, memindahkan, atau merekam sesuatu. Tekan atau ucapkan **Allow**. Untuk membayar atau menghapus, Anda harus mengeklik atau menekan tombolnya.

<kbd>Ctrl</kbd> + <kbd>Space</kbd> · **Ask Loft**

Suara sudah termasuk di Mac dan Windows. Di sana, ucapan Anda secara bawaan diubah menjadi teks di komputer Anda. Dalam percakapan langsung, suara Anda dikirim ke AI tersebut. ChatGPT juga mendengar Anda langsung jika **Turn speech into text on this computer** nonaktif, seperti kondisi awal di Linux. Periksa **Settings → Voice** sebelum berbicara. Jika mikrofon nonaktif, buka **Settings → Access**.

> [!IMPORTANT]
> Pilih **Stop** di bilah atau baki sistem untuk mengakhiri sesi. Jika pintasan global berfungsi, <kbd>Esc</kbd> menghentikan tugas dan tekanan kedua dalam satu detik menyembunyikan bilah. Di Hyprland, gunakan `loft --stop`, misalnya lewat <kbd>Super</kbd> + <kbd>Alt</kbd> + <kbd>Esc</kbd>. **Gemini Live dan MiniCPM Live terus berbagi mikrofon dan layar utama saat Anda diam.** MiniCPM memprosesnya di komputer ini. **Start listening when Loft opens** mulai berbagi saat aplikasi dibuka. Tutup jendela pribadi dan awasi tindakan. **Stop** hanya membatalkan pekerjaan yang belum dijalankan.

[Loft · Security](../../SECURITY.md)

### Gunakan bahasa Anda

Buka **Settings → Voice → Language**. Pilih **Automatic** untuk berganti bahasa atau bahasa Indonesia untuk perintah suara pendek dan jawaban. Ketik `Gulir ke bawah` · `Gulir ke atas` · `Buka kalkulator` · `Buka peramban` untuk menjalankan perintah lokal. Permintaan rumit dan dukungan suara bergantung pada model.

[**Language**](../screenshots/settings-voice.png) · [Whisper](../local.md#add-voice-with-whisper) · [`phrases.json`](../../app/phrases.json)

## Tampilan Loft

| **Ask Loft** | **Settings** |
| --- | --- |
| ![Ask Loft](../screenshots/bar-reply.png) | ![Settings](../screenshots/settings-main.png) |
| **Your AI** | **Access** |
| ![Your AI](../screenshots/setup-ai.png) | ![Access](../screenshots/setup-access.png) |

[**Voice**](../screenshots/settings-voice.png) · [**Ask before**](../screenshots/settings-ask.png) · [**More**](../screenshots/settings-more.png)

<a id="compare"></a>

## Perbandingan Loft dan OpenAI Skydive

| | Loft | [OpenAI Skydive](https://openai.com/index/meet-skydive/) |
| --- | --- | --- |
| Unduh | [macOS · Windows · Linux](#download) | [ChatGPT · macOS 26+](https://learn.chatgpt.com/docs/features/skydive) |
| Pilih koneksi dan model | [ChatGPT · Gemini Live · OpenRouter](#connections) · [Ollama · Whisper](#local) | OpenAI · ChatGPT |
| [Biaya](#costs) | $0 · [MIT](../../LICENSE) | [ChatGPT Pro · Business Premium](https://learn.chatgpt.com/docs/features/skydive) |

**Apa saya perlu ChatGPT?** Tidak. Perintah bawaan bisa digunakan tanpa akun. Layanan cloud mungkin mengenakan biaya tambahan.

**Bisakah saya memakai perintah suara tanpa internet?** Bisa. **Keep it on this Mac** / **this PC** — Privat dan gratis setelah sekali unduh 1.9 GB. [Jalankan secara lokal](#local)

**Apa yang bisa saya minta dari Loft?** “Tunjukkan tombol untuk membisukan mikrofon.”

[Loft vs. OpenAI Skydive (English)](../../README.md#loft-vs-openai-skydive) · [FAQ (English)](../../README.md#frequently-asked-questions)

<a id="connections"></a>

## Pilih koneksi dan model

| **Settings → Your AI** | Pilih koneksi dan model |
| --- | --- |
| **Use ChatGPT** | Memakai paket ChatGPT Anda. |
| **Keep it on this Mac** / **this PC** | Privat dan gratis setelah sekali unduh 1.9 GB. |
| **Use an API key** | OpenAI · Google · OpenRouter · Vercel · DeepSeek · TrustedRouter |
| **Connect your own server** | [Ollama](../local.md#ollama) · [MonstarX Studio](../local.md#monstarx-studio) · LM Studio · vLLM · Azure OpenAI |

| **Use an API key** | **Model** | **Live conversation** |
| --- | --- | --- |
| [OpenAI API](https://platform.openai.com/api-keys) | `gpt-6.1-terra` | `gpt-realtime-2.1` |
| [Google AI Studio](https://aistudio.google.com/apikey) | `gemini-4-neon` | `gemini-4-live` |
| [OpenRouter API](https://openrouter.ai/settings/keys) | `openai/gpt-6.1-terra` | `google/gemini-3.8-live` |
| [Vercel AI Gateway](https://vercel.com/d?to=%2F%5Bteam%5D%2F%7E%2Fai-gateway%2Fapi-keys) | `openai/gpt-6.1-terra` | – |
| [DeepSeek API](https://platform.deepseek.com/api_keys) | `deepseek-flash` | – |
| [TrustedRouter API](https://trustedrouter.com/console/api-keys) | `anthropic/claude-haiku-5.5` | – |

`GEMINI_API_KEY` · `OPENROUTER_API_KEY` · `TRUSTEDROUTER_API_KEY` · `AI_GATEWAY_API_KEY` · `DEEPSEEK_API_KEY` · `OPENAI_API_KEY`

[What leaves your computer? (English)](../../SECURITY.md#what-leaves-your-computer)

<a id="local"></a>

## Jalankan secara lokal

- **Keep it on this Mac** / **this PC** — Privat dan gratis setelah sekali unduh 1.9 GB.
- **Connect your own server** — Di Linux, atau untuk model Anda sendiri, jalankan server lalu masukkan alamatnya. Suara di Linux memerlukan Whisper.

```sh
git clone https://github.com/saadkamal/monstarx-studio.git
cd monstarx-studio
npm run setup:loft -- whisper
npm run loft -- whisper
```

[Ollama](../local.md#ollama) · [MonstarX Studio](../local.md#monstarx-studio) · [Whisper](../local.md#add-voice-with-whisper)

<a id="latency"></a>

## Kecepatan respons

Saya menulis tentang kapan aplikasi mengambil tangkapan layar, mengapa beberapa model melewatkan kotak centang yang sama, dan apa yang saya pelajari dari pengujian audio dan video langsung. [Artikel teknis](https://focusonyoursite.github.io/loft/inside-loft/)

Skydive terus melihat dan mendengar ketika bertindak. Saya tidak menemukan API publik OpenAI untuk sesi desktop lengkap saat membuat proyek ini. Gemini Live tetap menerima pembaruan saat bertindak, dengan batas satu bingkai per detik. Loft memeriksa perintah bawaan dahulu dan menangkap layar sesuai kebutuhan.

Dalam pengujian layar simulasi berubah dari biru ke merah di tengah ucapan. Kedelapan percobaan memilih merah. Median sambung Gemini 4 Live dan Gemini 3.8 Live masing-masing 0.83 dan 3.47 dtk, sementara median akhir ucapan hingga permintaan tindakan 1.31 dan 1.16 dtk. Pengujian memakai audio sintetis dan API nyata, diukur sebelum klik atau penekanan tombol.

Di M3 Max 48 GB, setelah Whisper siap, perintah menggulir perlu 369 ms dan 309 ms pada pengulangan, tanpa tangkapan layar. Tabel membandingkan median dari gambar di memori sampai verifikasi posisi pada tujuh kontrol. Percobaan yang meleset ikut dihitung.

| Ollama / Studio | ms | ✓ / 7 |
| --- | ---: | ---: |
| Qwen3-VL 2B · Ollama | 1140 | 7 |
| Gemma 3 4B · Ollama | 1580 | 1 |
| Qwen4 35B-A3B · Studio | 1770 | 7 |
| Qwen3-VL 4B · Ollama | 2330 | 7 |
| Qwen3-VL 8B · Ollama | 4940 | 7 |

MiniCPM Live mengenali warna baru dalam enam percobaan dengan model sudah siap. Median jawaban teks 1.31 dtk. Dalam pengujian terpisah, **Memory Saver** mengurangi puncak memori terukur dari 11.47 ke 9.89 GiB.

[Gemini Live API](https://aistudio.google.com/docs/live-api/capabilities#sending-video) · [Skydive](https://learn.chatgpt.com/docs/features/skydive) · [Gemini Live / Ollama / Studio](../latency.md) · [JSON](../benchmarks/)

<a id="costs"></a>

## Biaya

Loft gratis. Model lokal dan perintah bawaan tidak dikenai biaya API. ChatGPT memakai kuota Codex. Tabel dalam USD mengasumsikan 30 perintah 6 detik per jam, satu tindakan dan satu tindak lanjut per perintah, serta sesi baru setiap tiga perintah. Dua skenario Gemini Live memiliki jumlah perintah sama dan lama berbagi berbeda.

| API | 1 h | 5 h | 8 h |
| --- | --- | --- | --- |
| OpenAI · GPT-Realtime-2.1 mini | $0.22 | $1.10 | $1.76 |
| OpenAI · GPT-Realtime-2.1 | $1.33 | $6.63 | $10.61 |
| Vercel AI Gateway · Gemini 4 Neon Fast | $0.92 | $4.58 | $7.34 |
| OpenRouter · Gemini 4 Neon | $0.55 | $2.76 | $4.41 |
| Gemini Live · 10 min / h | $0.63 | $3.15 | $5.04 |
| Gemini Live · 60 min / h | $3.08 | $15.39 | $24.63 |

[USD](../costs.md)

## Perintah bawaan

Tekan **Stop** dahulu jika mikrofon atau layar masih dibagikan. Ketik `open calculator`, `open files`, atau `open browser` untuk membuka aplikasi yang tersedia. `scroll down`, `scroll up 400`, dan `scroll down a little` menggulir di bawah penunjuk.

Coba `next tab`, `zoom in`, `open downloads`, `select all`, atau `bold the selection`. Kirim `click` dengan <kbd>Enter</kbd> untuk mengeklik di lokasi penunjuk. `type Hello` mengetik di aplikasi aktif, `press primary+a` menekan Command+A di Mac atau Ctrl+A di Windows dan Linux, dan `label Look here` menampilkan label sementara.

`screenshot` mengganti isi papan klip dengan gambar layar. `record 3` menyimpan WebM senyap di Movies atau Videos, dengan pilihan durasi 1–15 detik. Dari 20 kali `label` pada Apple Silicon dengan bilah terbuka, median pembaruan label 7.7 ms dan persentil ke-95 10.1 ms, sebelum penyegaran layar.

[**`open downloads` · `next tab` · `zoom in` · `a little more`**](../commands.md)

## Pemecahan masalah

Suara sudah termasuk di Mac dan Windows. Di sana, ucapan Anda secara bawaan diubah menjadi teks di komputer Anda. Dalam percakapan langsung, suara Anda dikirim ke AI tersebut. ChatGPT juga mendengar Anda langsung jika **Turn speech into text on this computer** nonaktif, seperti kondisi awal di Linux. Periksa **Settings → Voice** sebelum berbicara. Jika mikrofon nonaktif, buka **Settings → Access**. [GitHub Issues](https://github.com/focusonyoursite/loft/issues)

[Linux / Omarchy](../linux.md) · [`loft.lua`](../../packaging/omarchy/loft.lua) · [GitHub Issues](https://github.com/focusonyoursite/loft/issues/new?template=bug.yml)

<a id="build-from-source"></a>

## Bangun dari kode sumber

Aplikasi, pengujian, dan paket tiga platform dibuat dengan [GPT-6.3 Astra](https://developers.openai.com/api/docs/models/gpt-6.3-astra) di Codex.

Pakai Node.js 24 dan npm. Di Linux pasang [alat desktop](../linux.md) dulu.

```sh
git clone https://github.com/focusonyoursite/loft.git
cd loft
npm ci
npm start
```

`npm run check` memeriksa format dan tes luring, `npm run smoke` menjalankan tes grafis terisolasi dengan layar sintetis, `npm run pack` membangun aplikasi tanpa pemasang, dan `npm run dist` membuat paket. `npm run test:local -- ollama` menguji model lokal. `npm run test:gemini` memakai API nyata yang mungkin dikenai biaya.

[CONTRIBUTING.md](../../CONTRIBUTING.md) · [`app/`](../../app/) · [MIT](../../LICENSE)

Loft adalah proyek independen dengan [lisensi MIT](../../LICENSE). Anda boleh menggunakan, mengubah, dan membuat fork tanpa akun Loft atau backend privat. Model dan layanan pihak ketiga memiliki ketentuan masing-masing. [Kredit pengujian](../../demo/README.md#credits).

© 2026 Saad Kamal
