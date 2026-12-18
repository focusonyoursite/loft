# Architecture Decisions

- [2026-12-17] | Establish standalone Loft (`app.loft.desktop`) brand identity | Decouple product identity, packaging, and roadmap for NL/EU commercial use.
- [2026-12-17] | Google-first default with Google AI Ultra profiles (`Live`, `Fast`, `Deep`, `Auto`) and full multi-provider/local switching | Maximize Google AI Ultra capabilities (`gemini-4-live`, `gemini-4-neon`, `gemini-4-carbon`) while keeping 1-click user choice including 100% local mode.
- [2026-12-17] | Central `NetworkGate` + read-only `loft.policy.json` Air-Gapped Lock | Block unsolicited external requests by default and enforce hard offline/LAN guarantees for privacy-sensitive deployments.
- [2026-12-17] | 3-Tier Speed Engine (Tier 0 <20ms commands, Tier 1 <60ms UIA/AX direct actions, Tier 2 single-pass streaming AI + VRAM profiler) | Eliminate redundant LLM sorting calls, fixed delay chains, and VRAM spills on 4 GB GPUs.
- [2026-12-17] | Architectural Graphite & Signal Emerald design system with floating Command Palette & 1-Screen Setup | Replace mountain gradients and 7-step wizard with a fast, neutral, high-contrast desktop instrument.
- [2026-12-18] | Native Kotlin + Jetpack Compose Android client in monorepo android/ (BYOK APK via AccessibilityService) | Share design tokens/phrases/releases with Desktop while achieving low-RAM native AccessibilityService, 1 fps takeScreenshot, and TYPE_ACCESSIBILITY_OVERLAY.

- [2026-12-18] | Adopt `branding-next` Braun / Industrial Orange identity (`A2` Matte Obsidian & Safety Orange `#FF5A1F`, `L1` Architectural Corner mark, `T1` industrial sans/mono hierarchy, `V5`/`V6` LED Grid & Kinetic Halo, `TX4` Subtitles + Intent Chips) | Differentiate Loft with a tactile hardware-inspired visual system across Desktop and Android while preserving `#34D399` for safe/connected semantics.
- [2026-12-18] | Adopt `L4` 5×5 Dot-Matrix `L` brand mark + live-switchable `A1–A6` subthemes (default `A2` Braun, including `A6` Nordic Polar Daylight Light Mode) | Unify the Desktop/Android logo with the V5 LED Grid aesthetic while giving users 1-tap theme switching across dark and daylight palettes.
- [2026-12-19] | Desktop physical mouse/keyboard takeover auto-pause removed; speech/Stop/Esc/Privacy Pause control pausing while focus/target checks stay active | Explicit user request overriding AGENTS.md desktop-control takeover default.
