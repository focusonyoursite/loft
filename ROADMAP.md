# Loft roadmap

**First, make everyday commands dependable.** You should be able to install Loft, open an app, scroll a page, type in the intended window and stop the moment you take over. A missed command is frustrating. A command that reaches the wrong window can do harm. We fix that risk first.

The [latest release](https://github.com/focusonyoursite/loft/releases/latest) tells you what you can download. A change merged into `main` can still be waiting for a release. Follow [#144](https://github.com/focusonyoursite/loft/issues) for progress and to discuss priorities.

## Now · 0.9.0 and reliability

[Loft 0.9.0](https://github.com/focusonyoursite/loft/releases/tag/v0.9.0) has a new look and a new setup on macOS, Windows and Linux. On Mac and Windows you can speak right after installing it, and you can keep the AI on your own computer. Loft walks you through each permission and asks for approval when a mistake would cost something. See [every screen](design/SCREENS.md), [each step](design/FLOWS.md) and [the rules behind them](DESIGN.md).

We still need a Windows 11 result with Smart App Control enabled. The issues below track what we’re checking next.

| Priority | What a good result looks like |
| --- | --- |
| Windows launch [#110](https://github.com/focusonyoursite/loft/issues) · [#157](https://github.com/focusonyoursite/loft/issues) | Both Setup and the ZIP launch on Windows 11 with Smart App Control on. Keep protection enabled. Report the build and which package you tried. |
| Input and interruption [#79](https://github.com/focusonyoursite/loft/issues) · [#106](https://github.com/focusonyoursite/loft/issues) · [#175](https://github.com/focusonyoursite/loft/issues) | Compare approving by mouse with the keyboard shortcut. Each should allow just one action. A change of target or user takeover cancels input. Try a blank document with sample text and tell us your display scale and input method. |
| Capture and Stop [#134](https://github.com/focusonyoursite/loft/issues) | A failed capture releases its stream. A fresh request can recover, and Stop ends sharing even if a request is still opening. A simulated failure test is particularly useful. |
| Local voice [#161](https://github.com/focusonyoursite/loft/issues) | On a sample page, compare typed and spoken `scroll down`. Tell us whether Whisper was ready, the last status shown and whether Stop ended listening. |

## Next · Close the gaps

- **App launching.** Check Chrome on both system and per-user Windows installs, including the missing-app case in [#28](https://github.com/focusonyoursite/loft/issues). Coordinate with the existing contributor before writing code.
- **Linux.** Verify that sharing ends on Stop on [GNOME Wayland](https://github.com/focusonyoursite/loft/issues). Check the [four experimental commands](docs/linux.md#niri-and-sway) on one display on [niri or Sway](https://github.com/focusonyoursite/loft/issues).
- **Regression tests.** In [#149](https://github.com/focusonyoursite/loft/issues), show that replaying a workflow after a manual page change cannot click Next twice. In [#45](https://github.com/focusonyoursite/loft/issues), start with a simulated desktop that changes focus during approval.

## In progress · A simpler Loft

- **Linux.** Include speech in the download, as on Mac and Windows. Today it needs [Whisper set up separately](docs/local.md#add-voice-with-whisper).
- **What’s left of the new design.** [What’s built so far](DESIGN.md#whats-built) lists the parts still to come.

## Later · Larger changes

We’ll revisit new providers, wider platform support and longer automation plans once the affected commands have repeatable tests and someone can maintain them. Proposals that expand access need a clear consent model, a way to stop safely and a failure test. A timer expiring is never consent.

### Competitive & NOCA-inspired ideas (planned, not built yet)

- **Evidence Gate & `expectedEpoch` (P1).** Require cited, non-expired post-action observations before declaring a multi-step task complete, and reject approval grants whose captured epoch went stale while waiting.
- **Distribution & field benchmarks (P0).** Complete Android release keystore signing, desktop code-signing, and record a physical S23 Ultra ↔ Windows 11 encrypted LAN-sync round-trip benchmark in `docs/benchmarks/`.
- **Delta-frame & speculative pre-warm (P1).** Adaptive JPEG quality and pre-connect before end-of-speech to narrow cloud-stream latency gaps without extra API spend.
- **Simple / Expert UI & configurable takeover policy (P1).** Progressive disclosure for non-technical users, plus an explicit toggle for whether physical mouse/keyboard input pauses desktop control.
- **Opt-in CDP browser bridge (P2).** Optional DOM-indexed browser actions on `127.0.0.1:9222` alongside pixel/UIA control.
- **Granular capability scopes in `loft.policy.json` (P2).** Separate network access from action permissions (`computer.act.visual`, `browser.dom`, `clipboard.write`).
- **SQLite WAL task/evidence ledger + verify-first recovery (P2).** Persist interrupted multi-step tasks and verify live target state before resuming rather than replaying completed clicks.
- **Team / agency presets (P3).** Reusable `loft.policy.json` and workflow bundles for client deployments.

## How to help this week

Native speakers can [review a translated guide](https://github.com/focusonyoursite/loft/discussions). Even one clearer sentence about permissions or how to stop sharing helps.

Pick one case above. A single result, including a success, helps. Reply on the linked issue with the download version or source commit, OS, steps and outcome. Use sample data. [Report vulnerabilities privately](SECURITY.md). If you want to write a fix, [check for work in progress](CONTRIBUTING.md) first.

The [maintainer](GOVERNANCE.md) updates this page when priorities change. In [roadmap discussions](https://github.com/focusonyoursite/loft/discussions) we track **released**, **merged on main** and **needs testing**. Release dates depend on verification.
