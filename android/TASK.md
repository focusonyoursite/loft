# Loft for Android (`app.loft.android`)

## 1. Doel & Buiten scope
- **Doel:** Native Kotlin + Jetpack Compose Android-app voor spraak- en tekstbediening over normale apps op de Samsung Galaxy S23 Ultra (`SM-S918B/DS`, Android 17) en andere Android 12–17 toestellen, uitgebracht als gesigneerde publieke BYOK APK.
- **Buiten scope:** Google Play Store-distributie (`IsAccessibilityTool`), iOS/iPhone-app, root/Shizuku-hacks en gebundelde multi-GB LLM-gewichten in de APK.

## 2. Interfaces & Types
- `SecretStore` (`KeyVault`): `saveKey(provider, key)`, `readKey(provider)`, `deleteKey(provider)`, `hasKey(provider)`
- `NetworkGate`: `evaluate(url, mode, allowElevenLabs)` -> `GateDecision(allowed, reason)`
- `LoftStep` (`Tap`, `DoubleTap`, `LongPress`, `Swipe`, `TypeText`, `ClickNode`, `GlobalNav`, `OpenApp`, `Wait`)
- `ActionGuard`: `validateBatch(steps, state)`, `classifyRisk(steps, targetLabels)`, `recheckBeforeStep(expectedEpoch, expectedPackage, step, state)`
- `UiTreeSnapshot` & `UiTreeFilter`: `filterAndNormalize(...)`, `findUniqueMatch(nodes, query)`
- `LoftAccessibilityService` & `ServiceBridge`: `snapshotUiTree()`, `captureFrame(maxEdge)`, `executeValidatedBatch(steps, expectedPackage)`, `interruptByUser()`

## 3. Modulaire deeltaken
- [x] **Stap 1 — Scaffold, Theme & Veiligheidskern:** Gradle/Compose-project (`app.loft.android`), Graphite & Emerald tokens, `LoftLog`, `KeyVault`, `NetworkGate`, `ActionGuard`, AndroidManifest + accessibility XML.
- [x] **Stap 2 — `LoftAccessibilityService` & Screen Capture:** UI-tree snapshotter (`UiTreeFilter`), 1 fps rate-limited `takeScreenshot()`, `dispatchGesture()` + node/globale executor, directe interrupt bij `TYPE_TOUCH_INTERACTION_START` en `FLAG_SECURE`-blokkering + status-UI.
- [x] **Stap 3 — Zwevende Loft-balk & 1-Screen Onboarding:** `TYPE_ACCESSIBILITY_OVERLAY` zwevende balk (versleepbaar, schaalbaar, `Loft`/`Jij`-badge, goedkeuringskaart) + 1-Screen Onboarding (Samsung *Restricted Settings* & *Batterij Onbeperkt* + live key-validatie).
- [x] **Stap 4 — 3-Tier Engine & Google-First Live:** Tier 0 lokale NL/EN commando's, Tier 1 directe UI-node actie zonder LLM, Tier 2 **Gemini 4 Live** WebSocket (`AudioRecord`/`AudioTrack` 16/24 kHz + 1 fps video), **Gemini 4 Neon/Carbon** en **ElevenLabs `eleven_v4_turbo`**.
- [x] **Stap 5 — Multi-provider & 100% Lokaal:** OpenAI, OpenRouter, LAN Ollama, on-device spraak (`whisper.cpp` JNI / offline herkenning) en AICore/Gemini Nano-integratie.
- [x] **Stap 6 — Testen, Release-APK & Publicatieflow:** Live verificatie op Galaxy S23 Ultra (Android 17), release signing (buiten git), SHA-256 checksums en GitHub Releases APK-distributie.
