[← Sprog](README.md) · dansk · [English](../../README.md)

<p align="center">
  <a href="https://focusonyoursite.github.io/loft/"><img src="../social.png" width="600" alt="Loft"></a>
</p>

# Loft — Det bedste open source-alternativ til OpenAI Skydive

**Loft er en gratis AI-agent til macOS, Windows og Linux.** Bed den med stemmen eller på skrift om at åbne programmer, klikke og skrive i forskellige vinduer. Brug [ChatGPT](#connections) via Codex eller [Gemini Live](#connections), eller arbejd offline med [Ollama](#local) og [Whisper](#local).

**[Download og installation](#download)** · [Demonstration · 33 s](https://focusonyoursite.github.io/loft/#demo) · [Første start](#quick-start) · [Sammenligning af Loft og OpenAI Skydive](#compare)

<p align="center">
  <a href="https://focusonyoursite.github.io/loft/#demo"><img src="../screenshots/bar-reply.png" width="640" alt="Demonstration · 33 s"></a>
</p>

**“Kan du vise mig anmeldelserne?”** Loft finder den eneste anmeldelse på siden med det lyserøde kamera og gør opmærksom på, at den gælder den hvide model.

[Vælg en forbindelse](#connections) · [Lokale modeller](#local) · [Svartider og arkitektur](#latency) · [Omkostninger](#costs) · [Byg fra kildekoden](#build-from-source)

<a id="download"></a>

## Download og installation

[Loft 0.9.0](https://github.com/focusonyoursite/loft/releases/tag/v0.9.0) · [SHA-256](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/SHA256SUMS) · [Byg fra kildekoden](#build-from-source)

| Platformen | Download | Installation |
| --- | --- | --- |
| macOS · Apple Silicon | [DMG](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-mac-arm64.dmg) · [ZIP](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-mac-arm64.zip) | Åbn DMG-filen på Mac, og træk Loft til **Applications**. |
| Windows · x64 | [Setup.exe](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-win-x64-Setup.exe) · [ZIP](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-win-x64.zip) | Kør `Setup.exe` på Windows. For den bærbare ZIP, udvælg hele mappen og starte `Loft.exe`. |
| Linux · x64 | [AppImage](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-linux-x64.AppImage) · [tar.gz](https://github.com/focusonyoursite/loft/releases/download/v0.9.0/Loft-0.9.0-linux-x64.tar.gz) | **AppImage** — `chmod +x Loft-0.9.0-linux-x64.AppImage` → `./Loft-0.9.0-linux-x64.AppImage`. **tar.gz** — På Linux skal du installere værktøjerne, pakke arkivet ud og køre `./loft`. [Linux-vejledning](../linux.md) |

**Windows 0.9.0** · [Settings → More → Pause when I move the mouse → Less](../commands.md#gamepads-and-pointer-drift)

Find opdateringer i systembakken eller under **Settings → More → Updates**. Loft kan tjekke GitHub én gang om dagen og spørger først. Du opdaterer selv `tar.gz`-arkivet.

Installationsfilerne til macOS og Windows er signeret. Apple har notariseret både Mac-appen og diskbilledet. Installér `xdotool` til X11. Brug kun én aktiv skærm på Omarchy med Hyprland. [Omarchy / Hyprland](../linux.md)

[GNOME / Wayland](../linux.md#gnome-on-wayland)

## Demonstration

[![Loft indkøb via voice på Linux](../screenshots/bar-typing.png)](https://focusonyoursite.github.io/loft/#demo)

I demonstrationen finder Loft et lyserødt Instax Mini 13 hos JB Hi-Fi, åbner en anmeldelse og lægger kameraet i kurven efter anmodning. Optagelsen blev lavet på Linux med ChatGPT og GPT-6.3 Astra i tilstanden Fast. Kørslen tog 73 sekunder. Klippet på 33 sekunder er klippet for pauser og har fået syntetisk speak og musik. [Se med undertekster](https://focusonyoursite.github.io/loft/#demo) · [MP4](https://focusonyoursite.github.io/loft/#demo)

[![Anden demonstration · 3:40 · 2048 → LibreOffice → Excalidraw → skrivebordsbaggrund](../screenshots/setup-welcome.png)](https://focusonyoursite.github.io/loft/#stargazing)

[Anden demonstration · 3:40 · 2048 → LibreOffice → Excalidraw → skrivebordsbaggrund](https://focusonyoursite.github.io/loft/#stargazing)

<a id="quick-start"></a>

## Første start

1. Åbn Loft, og følg opsætningen. Den prøver mikrofonen, hjælper dig med at vælge en AI og beder om den adgang, den skal bruge.
2. Ingen konto? Vælg **Decide later**, og gør opsætningen færdig. Skriv derefter `label Hej` i bjælken, og tryk på <kbd>Enter</kbd>. En etiket vises kort. [`open downloads`](../commands.md) åbner mappen Overførsler.
3. Loft spørger, før den sender, køber, sletter, flytter eller optager noget. Tryk eller sig **Allow**. Betaling og sletning kræver et klik eller tasterne.

<kbd>Ctrl</kbd> + <kbd>Space</kbd> · **Ask Loft**

Stemmestyring følger med på Mac og Windows. Dér bliver tale som standard til tekst på din computer. I en livesamtale går din stemme til den pågældende AI. ChatGPT hører dig også direkte, hvis **Turn speech into text on this computer** er slået fra, som det er fra start på Linux. Se under **Settings → Voice**, før du taler. Er mikrofonen slået fra, så åbn **Settings → Access**.

> [!IMPORTANT]
> **Stop** — Afslut sessionen fra linjen eller menuen i systembakken. Gemini Live og MiniCPM Live deler lyd fra mikrofonen og din primære skærm, også når du er stille. MiniCPM behandler strømmen lokalt. **Start listening when Loft opens** — Aktivér denne indstilling for at starte delingen, så snart Loft åbner. Luk private vinduer, og hold øje med handlingerne. [Privatlivets fred og datastrømme](../../SECURITY.md)

<kbd>Esc</kbd> — Tryk én gang under en opgave for at stoppe den og igen inden for et sekund for at skjule linjen. Følg vejledningen til svævende vindue og genveje på Omarchy. <kbd>Super</kbd> + <kbd>Alt</kbd> + <kbd>O</kbd> / <kbd>Super</kbd> + <kbd>Alt</kbd> + <kbd>Esc</kbd> · `loft --stop` · [Hyprland](../../packaging/omarchy/loft.lua)

### Sprog og lokale kommandoer

**Settings → Voice → Language** — Vælg dit sprog til korte stemmebestillinger og svar, eller brug automatisk opdagelse til at skifte sprog. **Automatic** · [Byg fra kildekoden](#build-from-source) · [Sprogvalg](../screenshots/settings-voice.png)

Skriv de følgende eksempler i linjen for at køre dem uden en model. `Rul ned` · `Rul op` · `Åbn lommeregneren` · `Åbn browseren`

Skriv en kommando direkte ind i baren for at hoppe over modellen. Stop enhver live session først for at afslutte skærmen og mikrofon strømmene. Ved den første prøve skal der anvendes et tomt dokument eller en rullet side.

| Typ | Resultatet |
| --- | --- |
| `open calculator` · `open files` · `open browser` | Åbn en app, der er tilgængelig på dit skrivebord. |
| `scroll down` · `scroll up 400` · `scroll down a little` | Rul ned under pointeren. |
| `click` · `type Hello` | Klik på pointeren eller skriv ind i den aktive app. Tryk på Enter for at indsende. |
| `press primary+a` · `select all` | Vælg alt med Command+A på Mac eller Ctrl+A på Windows og Linux. |
| `next tab` · `zoom in` · `bold the selection` | Brug appens tastaturforkortninger. |
| `open downloads` | **Downloads** |
| `label Hej` | Vis et midlertidigt mærke. |
| `screenshot` · `record 3` | Udskift klippbordet med et skærmbillede eller gem en stille WebM i mappen Filmer eller videoer. Optagelsen går fra 1 til 15 sekunder. |

[**`open downloads` · `next tab` · `zoom in` · `a little more`**](../commands.md)

Længere anmodninger afhænger af modellen. For offline tale brug flersproget Whisper, når det understøtter sproget. Hvis man hvisker, kan man mislyde tale, og hvis man genkender en kommando, kan den handle øjeblikkeligt. [Whisper](../benchmarks/whisper.md)

| **Ask Loft** | **Settings** |
| --- | --- |
| ![Ask Loft](../screenshots/bar-reply.png) | ![Settings](../screenshots/settings-main.png) |
| **Your AI** | **Access** |
| ![Your AI](../screenshots/setup-ai.png) | ![Access](../screenshots/setup-access.png) |

[**Voice**](../screenshots/settings-voice.png) · [**Ask before**](../screenshots/settings-ask.png) · [**More**](../screenshots/settings-more.png)

<a id="compare"></a>

## Sammenligning af Loft og OpenAI Skydive

| | Loft | [OpenAI Skydive](https://openai.com/index/meet-skydive/) |
| --- | --- | --- |
| Download og installation | [macOS · Windows · Linux](#download) | [ChatGPT · macOS 26+](https://learn.chatgpt.com/docs/features/skydive) |
| Vælg en forbindelse | [ChatGPT · Gemini Live · OpenRouter](#connections) · [Ollama · Whisper](#local) | OpenAI · ChatGPT |
| [Omkostninger](#costs) | $0 · [MIT](../../LICENSE) | [ChatGPT Pro · Business Premium](https://learn.chatgpt.com/docs/features/skydive) |

**Skal jeg bruge ChatGPT?** Nej. De indbyggede kommandoer virker uden en konto. Cloudtjenester kan koste ekstra.

**Kan jeg bruge stemmen uden internet?** Ja. **Keep it on this Mac** / **this PC** — Privat og gratis efter én download på 1.9 GB. [Lokale modeller](#local)

**Hvad kan jeg bede Loft om?** “Vis mig knappen til at slå mikrofonen fra.”

[Loft vs. OpenAI Skydive (English)](../../README.md#loft-vs-openai-skydive) · [FAQ (English)](../../README.md#frequently-asked-questions)

<a id="connections"></a>

## Vælg en forbindelse

| **Settings → Your AI** | Vælg en forbindelse |
| --- | --- |
| **Use ChatGPT** | Bruger dit ChatGPT-abonnement. |
| **Keep it on this Mac** / **this PC** | Privat og gratis efter én download på 1.9 GB. |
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

## Lokale modeller

- **Keep it on this Mac** / **this PC** — Privat og gratis efter én download på 1.9 GB.
- **Connect your own server** — På Linux, eller til din egen model, starter du en server og skriver dens adresse. Stemme på Linux kræver Whisper.

```sh
git clone https://github.com/saadkamal/monstarx-studio.git
cd monstarx-studio
npm run setup:loft -- whisper
npm run loft -- whisper
```

[Ollama](../local.md#ollama) · [MonstarX Studio](../local.md#monstarx-studio) · [Whisper](../local.md#add-voice-with-whisper)

<a id="latency"></a>

## Svartider og arkitektur

Loft håndterer anerkendte lokale kommandoer direkte. For andre anmodninger optager den skærmen, når den valgte forbindelse har brug for et billede. Den tekniske artikel forklarer screenshot-beslutningen, hvorfor flere modeller syntes at gå glip af den samme kontrolkasse og hvordan live-audio- og videotests blev udført. [Indeni Loft](https://focusonyoursite.github.io/loft/inside-loft/)

På et simuleret skrivebord skiftede baggrunden fra blå til rød midt i taleklippet. Gemini Live svarede rød i alle otte forsøg, fire pr. model. Tabellen viser medianerne fra rigtige API-kald med syntetisk tale. Forbindelsen oprettes én gang pr. session. Den anden tid går fra talens slutning til første handlingsanmodning, før et klik eller tastetryk.

| Livmodell | Forbindelse i sekunder | Slut på tale til handling på få sekunder. |
| --- | ---: | ---: |
| Gemini 4 Live · Google AI Studio | 0.83 | **1.31** |
| Gemini 3.8 Live · OpenRouter | 3.47 | **1.16** |

Google begrænser video i Gemini Live til ét billede i sekundet. I forsøgene kom første handlingsanmodning efter talens slutning. Skydive måler tiden fra ny information vises til et klik, så tallene kan ikke sammenlignes direkte. [Skydive](https://learn.chatgpt.com/docs/features/skydive) · [Video begrænsning](https://aistudio.google.com/docs/live-api/capabilities#sending-video) · [Testmetode og data](../latency.md)

Med Whisper allerede indlæst på en M3 Max med 48 GB hukommelse tog en rullekommando 369 ms fra talens slutning til handlingsanmodningen og 309 ms ved gentagelse. Der blev ikke taget et skærmbillede. Ved 20 kørsler af `label` med åben linje på Apple Silicon var medianen 7,7 ms og 95-percentilen 10,1 ms frem til opdatering af overlejringen, før skærmens opdatering.

I de følgende tests blev der anmodet om, at synsmodellerne pegede på syv kontroller. Timing begynder med billedet i hukommelse og slutter efter Loft tjekker det foreslåede mærke. Også fejlskuddene tæller med.

| Vision model | Median i sekunder | Marker inde i målet |
| --- | ---: | ---: |
| Qwen3-VL 2B · Ollama | **1.14** | 7/7 |
| Gemma 3 4B · Ollama | 1.58 | 1/7 |
| Qwen4 35B-A3B · MonstarX Studio | 1.77 | 7/7 |
| Qwen3-VL 4B · Ollama | 2.33 | 7/7 |
| Qwen3-VL 8B · Ollama | 4.94 | 7/7 |

I et andet forsøg identificerede MiniCPM Live den nye farve i alle seks kørsler med en indlæst model. Medianen til et tekstsvar var 1,31 s. I en anden session sænkede **Memory Saver** serverens højeste målte hukommelsesforbrug fra 11,47 til 9,89 GiB. [Lokale modeltidspunkter og score](../latency.md#local-models) · [Rå resultater](../benchmarks/)

<a id="costs"></a>

## Omkostninger

Loft er gratis. Indbyggede kommandoer og lokale modeller koster ikke noget i API-gebyrer. ChatGPT bruger din Codex-kvote. Estimaterne i USD forudsætter 30 stemmekommandoer på seks sekunder i timen, én handling og én opfølgning pr. kommando samt en ny session efter hver tredje kommando.

| Forbindelse | 1 h | 5 h | 8 h |
| --- | ---: | ---: | ---: |
| OpenAI · GPT-Realtime-2.1 mini | $0.22 | $1.10 | $1.76 |
| OpenAI · GPT-Realtime-2.1 | $1.33 | $6.63 | $10.61 |
| Vercel AI Gateway · Gemini 4 Neon Fast | $0.92 | $4.58 | $7.34 |
| OpenRouter · Gemini 4 Neon | $0.55 | $2.76 | $4.41 |
| Gemini Live · 10 minutters deling pr. time | $0.63 | $3.15 | $5.04 |
| Gemini Live · 60 minutters deling pr. time | $3.08 | $15.39 | $24.63 |

Begge rækker for Gemini Live regner med de samme 30 kommandoer. Beløbet afhænger af, hvor længe mikrofon og skærm deles mellem kommandoerne. [Priser og forudsætninger](../costs.md)

## Fejlfinding og privatliv

- Hvis stangen ikke åbnes, skal du bruge tray-menyen til at kontrollere tastaturen. Hyprland kan opfange standardnøglerne. Følg Omarchy- vejledningen og prøv stop- genvej før du delegerer skrivebordsaktioner. [Linux-vejledning](../linux.md)
- Hvis klikker, skriver eller indfanger ikke lykkes, skal du tjekke tilladelser på macOS og de nødvendige desktopværktøjer på Linux. Testen mod et tomt dokument og tjek pointerjusteringen, hvis der anvendes skærmskalare. På Linux kan Loft bemærke pointerbevægelse under en opgave, men kan ikke pålideligt opdage, når du begynder at skrive.
- Cloududbydere kan modtage skærmoptagelser, lydoptagelser eller transkriptioner afhængigt af forbindelsen. Lokale tjenester bruger loopback-adresser. Andre software på computeren kan udgøre en lokal server, og en standset MiniCPM proces kan efterlade midlertidige mediefiler bag sig. [Sikkerhed og privatliv](../../SECURITY.md)

<a name="build-from-source"></a>

<a id="build-from-source"></a>

## Byg fra kildekoden

Appen, testene og pakkerne blev lavet med [GPT-6.3 Astra](https://developers.openai.com/api/docs/models/gpt-6.3-astra) i Codex.

Brug Node.js 24 og npm. På Linux skal du først installere værktøjerne. [Linux-vejledning](../linux.md)

```sh
git clone https://github.com/focusonyoursite/loft.git
cd loft
npm ci
npm start
```

| Kommando | Formålet |
| --- | --- |
| `npm run check` | Kontroller formateringen og køre offline-testene. |
| `npm run smoke` | Start en isoleret grafisk test med syntetiske skærmdata og ingen modelopkald. |
| `npm run test:gemini` | Mål en Gemini Live-ansøgning med et simuleret skrivebord. API-gebyrer kan være gældende. [Testanvisninger](../latency.md#run-it-yourself) |
| `npm run test:local -- ollama` | Test en lokal model mod screenshots. [Lokale benchmarks](../latency.md#local-models) |
| `npm run pack` | Bygg og inspicér en upakket app til det nuværende operativsystem. |
| `npm run dist` | Bygg installerere og arkiver til målsystemet. |

Når du rapporterer en fejl, skal du inkludere dit operativsystem, den indgang du prøvede og hvad der skete. Den bidragende vejledning forklarer skrivebordsdrivere, kommandoanvisning, modelsessioner og release-kontroller. [Rapportere et problem](https://github.com/focusonyoursite/loft/issues/new?template=bug.yml) · [Medvirkende vejledning](../../CONTRIBUTING.md)

## Licens

MIT-licensen giver ret til at bruge, ændre og lave egne versioner af Loft. Du behøver hverken en Loft-konto eller en privat server. Tredjepartsmodeller og -tjenester har deres egne vilkår. [MIT](../../LICENSE) · [Benchmark-kreditter](../../demo/README.md#credits)

Copyright 2026 Saad Kamal and Loft contributors.
