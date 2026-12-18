# Components

Build new screens from these. Each entry names its selector in [prototype.html](prototype.html), so you can open the real thing and read its styles. Sizes are in px at 100%. Names like `label` and `well` are tokens from [tokens.json](tokens.json), available in the app as `var(--size-label)` and `var(--color-well)`.

Every component needs a hover, pressed, focused and disabled state, tactile press feedback (`scale(0.98)`), and works with the keyboard, Reduce Motion and a longer language. Entries below only mention what’s special.

| In the bar                          | In setup                                      | Shared                                  | On the screen                     |
| ----------------------------------- | --------------------------------------------- | --------------------------------------- | --------------------------------- |
| [Bar](#bar)                         | [Setup window](#setup-window)                 | [Button](#button)                       | [Marks](#marks)                   |
| [Sheet](#sheet)                     | [Setup shell](#setup-shell)                   | [Text link](#text-link)                 | [Cursor](#cursor)                 |
| [Command palette](#command-palette) | [Sky](#sky)                                   | [Status circle](#status-circle)         | [Highlight ring](#highlight-ring) |
| [Voice shape](#voice-shape)         | [Altimeter](#altimeter)                       | [Row](#row)                             |                                   |
| [Approval](#approval)               | [AI choice](#ai-choice)                       | [Switch](#switch)                       |                                   |
| [Notice](#notice)                   | [Microphone button](#microphone-button)       | [Segmented control](#segmented-control) |                                   |
| [Reply](#reply)                     | [Card](#card)                                 | [Choice list](#choice-list)             |                                   |
| [Settings page](#settings-page)     | [Key or address field](#key-or-address-field) | [Progress line](#progress-line)         |                                   |
| [Menu](#menu)                       | [Key caps](#key-caps)                         | [Privacy line](#privacy-line)           |                                   |
|                                     | [Permission helper](#permission-helper)       |                                         |                                   |
|                                     | [Practice coach](#practice-coach)             |                                         |                                   |
|                                     | [Summary chips](#summary-chips)               |                                         |                                   |

## Bar

`.bar` · see `bar`, `bar-typing`, `bar-listening`, `bar-working`

Loft’s home. Everything in daily use grows out of it and returns to it.

```
[ logo 28 ] 9 [ words or voice shape ] 9 [ state ] [ round button 30 ]
```

| Property | Value                                                                                                |
| -------- | ---------------------------------------------------------------------------------------------------- |
| Height   | 42                                                                                                   |
| Width    | 240 idle, 320 pointed at or typing, otherwise fitted to its words, 400 at most                       |
| Corner   | `sheet`                                                                                              |
| Fill     | `surface-top` to `surface-bottom`, edge `line`                                                       |
| Text     | `label`, cut with … only as a last resort                                                            |
| Place    | Centered at the top of the work area, 7 below the menu bar. People can drag it, and it returns there |

| State                | Middle                                         | Right side                    |
| -------------------- | ---------------------------------------------- | ----------------------------- |
| Idle                 | “Ask Loft…” in `text-3`                        | Microphone                    |
| Pointed at or typing | Their words                                    | Settings, microphone          |
| Listening            | Voice shape                                    | Stop                          |
| Working              | What it’s doing, such as “Reading your budget” | Spinner, stop                 |
| Waiting              | “Waiting for you”                              | Small voice shape, stop       |
| Recording            | Red dot, “Recording, 0:04 of 0:10”             | Stop                          |
| Paused               | “Paused. You took over.”                       | **Carry on**                  |
| Done                 | What it did                                    | Green tick, gone in 2 seconds |

**Behavior.** Width changes in `move` from the center, so the middle never jumps. The settings button has no size until it’s needed, but is always in the Tab order. The stop button replaces the microphone in the same spot, so a second click there always stops.

**Accessibility.** The field is labelled “Ask Loft”. State changes go to one polite live region.

**In the app.** `app/bar.html`, `app/bar.js`, `app/bar-bounds.js`. Resize the window before growing and after shrinking, so nothing is cut off during the animation. Transparent areas must let clicks through.

## Sheet

`.sheet` · see `bar-reply`, `settings`, `ask-send`

The bar, opened downward. The bar stays as its top row.

| Property | Value                                                                                                |
| -------- | ---------------------------------------------------------------------------------------------------- |
| Width    | 352                                                                                                  |
| Corner   | `sheet`, the same as the bar, so it looks like one object                                            |
| Padding  | 4 above, 16 at the sides and below                                                                   |
| Height   | Fits its content, up to the bottom of the screen less 24. Then the content scrolls and the bar stays |

Opens in `move`. Escape closes it. Only one is ever open. If it would leave the screen it shifts sideways, then returns.

## Command palette

`.palette`, `.palette-list`, `.palette-row`, `.palette-row.active`, `.palette-meta`, `.privacy-pill`, `.privacy-dot`, `.profile-chip` · see `bar-typing`, `bar-reply`

An expandable architectural graphite list below the bar for fast keyboard command discovery, profile switching (`Auto`, `Live`, `Fast`, `Deep`, `Local`), and live privacy status.

| Property        | Value                                                                                                                             |
| --------------- | --------------------------------------------------------------------------------------------------------------------------------- |
| List max height | 260, scrollable with `overscroll-behavior: contain`                                                                               |
| Row             | `min-height: 36`, corner `control`, hover `fill`, active `.palette-row.active` uses an `accent` tint and `1px` `sky` full outline |
| Metadata        | `.palette-meta` in `caption`, `text-3`, `tabular-nums`, right aligned                                                             |
| Indicators      | `.privacy-pill` with `.privacy-dot` (`ok` local, `warn` cloud, `stop` blocked) and `.profile-chip` (`accent` when active)         |

**Behavior.** Arrow keys move `.active` cleanly; Enter executes the selected row; Escape collapses the palette without closing the bar.

## Voice shape

`canvas[data-wave]` · see `bar-listening`

A live waveform ridge that rises with the voice. It proves the microphone works, so it must follow the real level. Never play a canned animation.

104 by 26 when listening, 56 wide while waiting for an answer. Rendered in white and `ice`. Quiet still shows a low ridge, so it’s never mistaken for broken. Reduce Motion: the ridge changes height in place. It’s decorative to a screen reader, which hears “Listening”.

## Approval

`.pic` is its picture · see `ask-send`, `ask-click`, `ask-pay`

A sheet that asks one question.

1. **The question**, `heading`. It names the action and what it touches: “Send this to Sam?”, “Pay $95.00?”
2. **Exactly what**, `label` in `text-2`. The real words, amount or place. Never a summary by the AI of its own plan.
3. **A picture**, 104 high, when Loft will click something whose name might mislead. It’s a crop of the real screen with the target ringed.
4. **Two buttons**, equal width. The way out is on the left and says what it does: “Don’t send”. **Allow** is on the right.
5. **What to say**, when voice is on: “Say ‘Allow’ or ‘Don’t send’”. Paying and deleting say “Click Allow to pay. Voice can’t approve this.”

**Behavior.** Focus starts on the way out, so a stray Return can’t approve anything. The buttons ignore clicks for the first 400 ms. Escape and 24 seconds of silence mean no. If what’s on the screen changes while it’s open, the question closes and Loft looks again.

**Security.** Text from a page or from the AI is shown as plain text, with line breaks and hidden characters made visible. It can’t change the question, the buttons or the size of the sheet. Long text scrolls, and Allow stays off until its end has been reached.

**Accessibility.** `alertdialog`, labelled by the question and described by the details.

**In the app.** `app/controls/review.html`, `review.js` and `question.js`. It’s a separate window that covers the bar, so nothing in the bar can answer. It never takes the keyboard from the app you’re using. Running a command and clicking something Loft can’t read need a hand too, like paying and deleting.

## Notice

`note()` in the script · see `off-offline`, `update-daily`, `update-ready`

The same sheet with a heading, one or two sentences and two buttons. For anything that went wrong or needs a decision that isn’t an approval. Left is the quiet choice, right is the way forward. No icon and no red.

## Reply

`.long` · see `bar-reply`, `bar-long`

`label` at 1.45 line height with `text-wrap: pretty`. Bold only for the answer itself. Lists and paragraphs are 10 apart. Grows to 262 high, then scrolls. If the answer is about something visible, ring it on the screen at the same time. Text can be selected and copied. Links open in the browser after showing where they go.

## Settings page

`.ph2` is its header · see `settings-ai`, `settings-voice`

A sheet whose first row is a 30 back button and a `heading` title. The main page keeps the bar instead. Pages never nest more than three deep. Each is made of rows, choice lists and at most one pair of buttons.

## Menu

`#menu` · see `menu-mac`, `menu-tray`

| Property      | Value                                                       |
| ------------- | ----------------------------------------------------------- |
| Width         | 250 from the menu bar or tray, 216 from the Dock or taskbar |
| Item          | 32 high, 10 padding, corner `control`, text `label`         |
| Shortcut hint | `caption` in `text-3`, `tabular-nums`, right aligned        |
| Selected item | `accent` with white text                                    |
| Top           | Logo 32, “Loft”, and its state with a colored dot           |

Order: the fix if something is off, Stop if busy, then Ask Loft, Start listening, a line, Settings, Check for updates, a line, Quit. Leave out what can’t be used now. Don’t gray it out.

**Behavior.** Opens next to its icon and stays 10 inside the screen. Closes on a click elsewhere, Escape or a choice. Up, Down, Home, End and the first letter move through it.

**In the app.** `app/presence.js` decides the items. `app/menu.html` and `menu.js` draw them in a small window that closes on blur. The system draws the Dock menu and the Linux tray menu from the same items.

## Setup window

`#win` · see `welcome`

| Property | Value                                                                                |
| -------- | ------------------------------------------------------------------------------------ |
| Size     | 720 by 596, fixed. On a smaller screen it scales down, 80% at most                   |
| Corner   | `window`                                                                             |
| Heading  | 72 from the left, 92 from the bottom. Screens with a card put it at the top, 56 down |
| Buttons  | Back at the bottom left. Quiet link, then the main button, at the bottom right       |

One thing to read, one thing to do. Content arrives in `arrive`, heading first. The window steps aside for practice and for System Settings, then returns.

**In the app.** `app/setup.html`, `app/setup.js` and `app/setup.css` draw it. `app/setup-window.js` owns the windows and listens only to them.

## Setup shell

`.setup-shell`, `.setup-grid`, `.setup-row`, `.setup-badge`, `.setup-footer` · see `welcome`, `ready`

A compact 1-screen setup layout built on architectural graphite surfaces with Signal Emerald status badges.

| Part            | Role                                                                                          |
| --------------- | --------------------------------------------------------------------------------------------- |
| `.setup-shell`  | Full-window flex column with `space-8` horizontal padding                                     |
| `.setup-grid`   | `surface-solid` card (`radius: card`, `1px` `line` border) holding interactive checklist rows |
| `.setup-row`    | `min-height: 52`, `radius: control`, separated by `1px` `line` dividers                       |
| `.setup-badge`  | Pill indicator in `tabular-nums` (`ok` emerald when ready, `warn` amber when action needed)   |
| `.setup-footer` | Bottom action bar holding secondary/skip actions and the primary CTA                          |

## Sky

`#scene` · see `welcome`, `ready`

Architectural graphite backdrop rendered in code with no image files. In the app, `app/setup.css` pairs `surface-top` and `surface-bottom` with a subtle `sky` radial horizon glow, removing mountain clutter while preserving contrast. In the prototype, `scene` renders the step height transition in `climb`. Reduce Motion: jump to the height.

## Altimeter

`#rail` · see `mic`

Kept in the DOM for backward compatibility and screen-reader step announcements (`aria-hidden` in the app), hidden visually in `app/setup.css` to keep the 1-screen architectural layout uncluttered.

## AI choice

`.way` · see `ai`

One large card with the recommendation, 1.12 times as wide as the three beside it. The large card has the Signal Emerald gradient (`sky`, `accent`, `indigo`), “Best for most people” and a `title` heading. Small ones have a 26 icon, a `heading` and one `caption`. Clicking goes straight there. There’s no “select, then Continue”.

## Microphone button

`.micbig` · see `mic`, `off-mic`

112 round, Signal Emerald gradient, with a ring that spreads out every 2.2 seconds until it’s pressed. Does the same as the main button below it. Off: gray (`off`) with a line through it and no ring. Reduce Motion: a still ring.

## Card

`.card` · see `access`, `local`

Holds rows in setup. Corner `sheet`, 24 padding at the sides, translucent `surface-solid` architectural graphite. Never put a card in a card.

## Key or address field

`.keyw` holds `.key` · see `key`, `server`

52 high, corner `tile`, fill `well`, monospace 15. Keys are always hidden, with no way to reveal them. The result appears at the right end of the field: a status circle and the name of the service.

Recognition happens on the computer, from the start of the key. Nothing is sent until **Continue**. Focus shows a 2 px `ice` edge. Paste trims spaces and line breaks. The field never lands in logs, the clipboard history or an error message.

## Key caps

`.kc` in setup, `.caps` in Settings · see `shortcut`, `settings-shortcut`

Light keys with a side you can see (`key-face` and `key-side`). Labels match the keyboard: “control” and “space” on a Mac, “Ctrl” and “Space” on Windows. They move down 11 when the real key is pressed. In setup they can also be clicked.

## Permission helper

`.helper` with `.tile` · see `access-drag`

Floats below System Settings. Left: a 74 tile to drag. Right: the instruction, what it turns on, **Not now** and two dots for the two permissions. A faint copy of the tile flies toward the list every 2.8 seconds until it’s dragged.

**Behavior.** Loft checks the permission twice a second and moves on by itself. It should follow the System Settings window, and hide if that window closes. Return on the tile shows Loft in Finder as another way to add it.

**In the app.** `app/helper.html` and `drag` in `app/setup-window.js`, with `webContents.startDrag`. It stays at the bottom of the screen for now. A development copy shows up in the list as Electron, so test this with a packaged app.

## Practice coach

`#coach` · see `practice-1`, `practice-3`

A panel at the bottom of the real desktop, 70 from each side. `title` heading with the words to say, one line of support, three dots, back and **Skip**. After a task, Skip becomes **Continue**. It never covers the bar or the window being used.

## Summary chips

`.sum` · see `ready`, `off-ready`

One chip for each thing that’s on. Something that’s off is an amber button with “Turn on” in it. At most four.

## Button

`.btn` · `.btn.pri` is the main one, `.btn.sec` the quiet one

|         | Setup      | Sheet       | In a row or the bar      |
| ------- | ---------- | ----------- | ------------------------ |
| Height  | 42         | 36          | 30 to 34                 |
| Text    | `body` 600 | `label` 600 | `label` or `caption` 600 |
| Padding | 22         | 12          | 13 to 16                 |

Corner `pill`, which becomes `6px` on Windows. The main button is `primary` with `on-light` text. On bright scenes it’s `accent` with `text`. Pressed: 98% size (`scale(0.98)`). Disabled: `fill` with half-strength text, and the reason is visible nearby. While working, it keeps its width and changes its words.

## Text link

`.link`

For the quiet way out in setup: “Continue without voice”. `label` in `text-2` with a thin underline. Never the only way forward, and never next to another link.

## Status circle

`.st` · `.st.ok`, `.st.no`, `.st.go`

24 in setup, 20 in the bar. Empty outline: not yet. Spinner: working. `ok` with a tick: on. `warn` with a dash: needs you. The shape carries the meaning, so it works without color. Always has words beside it.

## Row

`.ln` · see `access`, `settings`

A title, an optional second line in `caption`, and a value or control on the right. 15 above and below in setup, 9 in settings, with a `line` between rows. If it opens something, the whole row is a button with an arrow and shows its current value. If it has a switch, the whole row flips it.

## Switch

`.sw`

36 by 21. On is `accent` (Signal Emerald), off is `off` graphite. The knob’s position shows the state without color. Applies at once. If it can’t, it flips back and says why. `role="switch"` with the row’s title as its name.

## Segmented control

`.where` · see `settings`

Two or three short words, for choices that are easy to compare. 26 high, set into `well`. For anything longer, use a choice list. Arrow keys move between segments.

## Choice list

`.md` · see `key-google`, `settings-ask`

One of several, with a circle at the left. A name, then one sentence on why you’d pick it. The first is the recommendation, marked “Suggested”. If one can’t be used, it’s dimmed and the sentence says why. Use `radiogroup` with arrow keys.

## Progress line

`.prog` in setup, `.up1` in the bar · see `local-getting`, `update-getting`

Real progress only, with numbers beside it: “0.9 of 1.9 GB”. If there’s no number, use the spinner. Never moves backward.

## Privacy line

`.safe` · see `key`, `server-done`

A small lock and one sentence that says who receives what. Green (`ok`) when it stays private. Amber, `.safe.warn`, when others could see it. It sits right below the field it’s about, and its name changes as soon as Loft knows the service.

## Marks

`.mk` · `.mk.pt` pointer, `.mk.bx` box, `.mk.li` underline, `.mk.nu` number · see `mark-label`, `mark-numbers`

Drawn over other apps, so they need to stand out on any background: `accent` (Signal Emerald) with a white 2 px edge and a soft shadow.

| Mark      | Size                        | Place                                                                      |
| --------- | --------------------------- | -------------------------------------------------------------------------- |
| Pointer   | 40, with a `label` bubble   | Outside the target, pointing in. Never covers it                           |
| Box       | 3 px line, corner `control` | 10 outside the target. Label below, or above near the bottom of the screen |
| Underline | 4 px                        | Just under the words                                                       |
| Number    | 27 square or wider          | Beside the target when there’s room, otherwise on its edge                 |

They appear in 500 ms, take no clicks and are left out of Loft’s own screenshots. Labels stay on one line up to 280 wide, then wrap.

**In the app.** `app/overlay.html`, `app/overlay.js`, `app/label.css`, `app/controls/numbers.js`.

## Cursor

`#cur` · see `practice-1`

Loft’s pointer, 34 across. It shows where Loft is about to click, gets there before the click, and dips as it presses. It’s separate from the person’s own pointer, and disappears as soon as they move the mouse.

## Highlight ring

`.ring` · see `bar-reply`, `practice-2`

A 3 px `sky` (Signal Emerald) outline with a soft glow, 9 outside the target. For “look here” while a reply is open. Shrinks onto the target once, then stays still.
