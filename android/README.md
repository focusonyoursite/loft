# Loft for Android (`app.loft.android`)

Native Kotlin + Jetpack Compose Android assistant for voice and text control over regular apps (Android 12–17 / API 31–37, tested on Samsung Galaxy S23 Ultra). Distributed as a public BYOK (Bring Your Own Key) and local-first APK via GitHub Releases.

---

## 1. Download & Verify SHA-256

Download both `loft-android-<version>-signed.apk` and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/focusonyoursite/loft/releases), then verify the checksum before installing:

**Linux / WSL2:**
```bash
sha256sum -c SHA256SUMS.txt
```

**macOS:**
```bash
shasum -a 256 -c SHA256SUMS.txt
```

**Windows (PowerShell):**
```powershell
$expected = (Get-Content SHA256SUMS.txt).Split(" ", [System.StringSplitOptions]::RemoveEmptyEntries)[0]
$actual = (Get-FileHash -Algorithm SHA256 .\loft-android-*-signed.apk).Hash.ToLower()
if ($actual -eq $expected.ToLower()) { "OK" } else { throw "SHA-256 mismatch!" }
```

Only install the APK if the SHA-256 digest matches `SHA256SUMS.txt`.

---

## 2. Install & Samsung One UI / Android 17 Setup

Because Loft is installed directly as a sideloaded APK (outside Google Play), Android protects Accessibility access behind **Restricted Settings** (*Beperkte instellingen*).

1. **Install the APK**
   - Transfer the verified APK to your phone (or install via `adb install -r loft-android-<version>-signed.apk`) and allow installation from your browser/files app when prompted.
2. **Allow Restricted Settings (*Beperkte instellingen toestaan*)**
   - Open **Settings → Apps → Loft** (*Instellingen → Apps → Loft*).
   - Tap the **⋮** menu in the top-right corner and choose **Allow restricted settings** (*Beperkte instellingen toestaan*). Confirm with your PIN or fingerprint.
   - *(Note: On Android 14–17 / One UI, the ⋮ option appears after Android has blocked Accessibility once—tap the Loft Accessibility toggle first if you do not see the ⋮ menu yet.)*
3. **Enable Accessibility Service (*Toegankelijkheid*)**
   - Open **Settings → Accessibility → Installed apps → Loft** (*Instellingen → Toegankelijkheid → Geïnstalleerde apps → Loft*).
   - Turn **Loft** on and confirm. The floating Loft bar appears immediately via `TYPE_ACCESSIBILITY_OVERLAY`.
4. **Set Battery to Unrestricted (*Batterij op Onbeperkt*)**
   - Open **Settings → Apps → Loft → Battery** (*Instellingen → Apps → Loft → Batterij*) and select **Unrestricted** (*Onbeperkt*) so Samsung One UI does not suspend the floating overlay or voice session in the background.
5. **Microphone permission**
   - Grant microphone permission when prompted inside Loft for hands-free voice control.

> **Control & safety:** Touching the screen immediately interrupts Loft (*Jij*-badge). Sensitive actions require explicit on-screen approval, and `FLAG_SECURE` screens (banking apps, password managers) are blocked from capture.

---

## 3. BYOK Key Setup & 100% Local Mode

All API keys are stored encrypted on-device in Android Keystore (`KeyVault`), with `android:allowBackup="false"`. Loft never switches providers silently or falls back to the cloud.

### Option A — Google AI Studio (Recommended · Google AI Ultra profiles)
1. Create a key at [Google AI Studio](https://aistudio.google.com/apikey).
2. Open Loft, select **Auto**, **Live**, **Fast**, or **Deep**, paste your key, and tap **Controleer en bewaar** (*Verify & save*).
3. In Google mode, `NetworkGate` restricts traffic strictly to `generativelanguage.googleapis.com` (Gemini 4 Neon, Carbon, and Live).

### Option B — 100% Local (*100% Lokaal* / LAN Ollama)
1. Select **100% Lokaal** for air-gapped on-device mode (zero cloud traffic; local `127.0.0.1:11434` endpoint) or choose **LAN Ollama** and enter your local network Ollama host (`http://<lan-ip>:11434/v1/chat/completions`).
2. No API key is required for local or LAN Ollama profiles.

### Optional Providers
Loft also supports BYOK keys for OpenAI, OpenRouter, DeepSeek, and optional ElevenLabs TTS (`eleven_v4_turbo`) when explicitly enabled.

---

## 4. Building a Release APK Locally

### Prerequisites
- JDK 21 (or JDK 17+) and Android SDK (`ANDROID_HOME` with API 36 platform/build-tools).

### Unsigned release build (default, zero secrets)
```bash
./android/scripts/build-release.sh
```
This runs `./gradlew testDebugUnitTest assembleRelease` (with R8 minification and resource shrinking enabled) and writes:
- `android/dist/loft-android-<version>-unsigned.apk`
- `android/dist/SHA256SUMS.txt`

Release builds **never** fall back to the debug keystore.

### Signed release build (outside git)
Generate a release keystore outside the repository (keep it backed up safely and never commit it):
```bash
keytool -genkeypair -v \
  -keystore "$HOME/.loft-signing/loft-release.jks" \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -alias loft-release
```

Configure signing using **either**:
1. **Local properties file (gitignored):** copy [keystore.properties.example](./keystore.properties.example) to `android/keystore.properties` and fill in your local path, alias, and passwords.
2. **Environment variables:**
   ```bash
   export LOFT_ANDROID_KEYSTORE_PATH="$HOME/.loft-signing/loft-release.jks"
   export LOFT_ANDROID_KEYSTORE_PASSWORD="..."
   export LOFT_ANDROID_KEY_ALIAS="loft-release"
   export LOFT_ANDROID_KEY_PASSWORD="..."
   ./android/scripts/build-release.sh
   ```

The script outputs `android/dist/loft-android-<version>-signed.apk` and `android/dist/SHA256SUMS.txt`.

### GitHub Releases Automation
Pushing an `android-v*` tag (for example `android-v0.9.0`) triggers [android-release.yml](../.github/workflows/android-release.yml):
- Optional repository secrets (`LOFT_ANDROID_KEYSTORE_BASE64`, `LOFT_ANDROID_KEYSTORE_PASSWORD`, `LOFT_ANDROID_KEY_ALIAS`, `LOFT_ANDROID_KEY_PASSWORD`) are decoded into `$RUNNER_TEMP`, used for signing, and removed in an `if: always()` cleanup step.
- Both the release APK and `SHA256SUMS.txt` are uploaded as workflow artifacts and attached to the GitHub Release.
