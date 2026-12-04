# Companion packs (GameNative Duo)

A companion pack gives a PC game a live status screen on the second display. On the AYN Thor, the
game runs on the top screen and the pack's page runs on the bottom one, like a 3DS. When a game
starts, GameNative loads the pack that matches it, reads values straight out of the game's memory
on the Thor itself, and redraws the page whenever a value changes.

## How it works

```
XServerScreen (game starts)
  └─ CompanionController.startIfPackMatches(exe path, Steam app id)
       ├─ PackRegistry      bundled assets/companion_packs/*  +  Android/data/app.gamenative/files/companion_packs/*
       ├─ CompanionSession  background thread, every pollMs:
       │     find the game process (/proc/*/cmdline)  →  open /proc/PID/mem
       │     find modules (file mapping, or PE-header scan for Wine's anonymous images)
       │     walk each value's pointer chain  →  validate  →  Snapshot
       └─ CompanionStatusView on a Presentation on the bottom display
```

* **No injection, nothing runs inside Wine.** Under Wine with Box64 or FEX, Windows addresses sit
  1:1 in the Linux process, so a Cheat Engine address found on Windows is read at the same address
  here. GameNative starts the game itself, so the game runs under the same Android user and its
  memory can be read.
* **Restarts.** When the process disappears, values turn grey (stale) and the session looks for the
  game again once a second. A new process means everything is looked up again: new process id, new
  module bases, and new signature hits.
* **Scene loads.** Chains are walked from the base on every tick, so a value follows its object when
  the game reallocates it. If a read fails or the value is outside `valid`, the last good value
  stays on screen, greyed out, instead of showing garbage.
* **Wrong game version.** If the pack pins a build (`game.build.peTimestamp`) and the running exe
  differs, the screen shows WRONG GAME VERSION and reads nothing.
* **Bottom screen in use.** The pack screen only starts if the external-display swap and the
  external-display input modes are off. It can be disabled with the `companion_packs_enabled` preference.

## pack.json

`//` line comments are allowed.

```jsonc
{
  "schema": 1,
  "id": "my-game",                     // folder name; a user pack with the same id replaces the bundled one
  "name": "My Game", "version": "1.0.0", "author": "me",
  "game": {
    "exe": ["Game.exe"],               // matched against the launched exe and the process command line
    "steamAppId": 123456,              // optional; lets the pack match before the exe path is known
    "pointerSize": 8,                  // optional; normally taken from the exe's PE header
    "build": { "module": "Game.exe", "peTimestamp": "0x5F3A1B2C" }  // optional build pin
  },
  "pollMs": 200,
  "values": {
    "hp": {
      "type": "i32",                   // i8 u8 i16 u16 i32 u32 i64 f32 f64
      "scale": 1,                      // multiplied after reading
      "valid": [0, 99999],             // reads outside this range are ignored
      "address": { "module": "Game.exe", "offset": "0x1A2B3C", "chain": ["0x10", "0x58", "0x14"] }
    },
    "hpMax": { "type": "i32", "address": { "absolute": "0x00A1B2C0" } },
    "mp": {
      "type": "f32",
      "address": {
        "aob": "48 8B 05 ?? ?? ?? ?? 48 85 C0 74 ??",   // must match exactly once ("unique": false to allow first hit)
        "scope": "Game.exe",            // module name, or "*" for all memory (slow; prone to false hits)
        "aobOffset": 3, "ripRelative": true,           // x64 [rip+rel32]: address = hit+3+4+rel32
        "chain": ["0x0", "0x2C"]
      }
    }
  },
  "screen": {
    "title": "MY GAME", "subtitle": "Status", "accent": "#3FA9F5", "background": "#10141C",
    "widgets": [
      { "type": "bar", "label": "HP", "current": "hp", "max": "hpMax",
        "markers": [{ "at": 25, "label": "Low" }],
        "bands": [{ "upTo": 25, "color": "#FF5252", "label": "Danger" }, { "upTo": 1e9, "color": "#3DDC84", "label": "OK" }] },
      { "type": "number", "label": "MP", "current": "mp", "format": "%.1f" },
      { "type": "swatch", "label": "Mood", "current": "mood", "bands": [ ... ] }
    ]
  }
}
```

### Pointer chains

`chain` uses Cheat Engine's order. Start at `module+offset`, then for each entry read a pointer and
add the entry. In the pointer scanner's result list that is **Offset 0, Offset 1, …** from left to
right. In CE's "Add address → Pointer" dialog the first offset is the **bottom** box.

A value without an `address` (`null`) is allowed. Its widget shows `--`, and if no value has an
address the screen shows NOT CALIBRATED.

## Widgets

| type     | shows | inputs |
|----------|-------|--------|
| `bar`    | label, "current / max", filled bar, markers; flashes red when things get worse and green when they get better | `current`, `max` (value id or number), `lowIsGood`, `markers`, `bands` |
| `number` | label and one big number | `current`, `format` |
| `swatch` | coloured tile with the matching band's label | `current`, `bands` |

Planned next, for party, inventory and map packs: list widgets (`party`, `inventory`) that read
arrays (`count` plus `stride`), text values (`utf16`/`ascii` strings), and a `map` widget. The
reader already supports everything these need except arrays and strings.

## Testing a pack without the Thor

`tools/companion-test/run.sh` builds a small Linux program that mimics a Wine game: a fake
`mono.dll` PE image in anonymous memory, with HP behind a pointer chain. It then runs the real
reader against it: damage, healing, max-HP change, the object moving on the heap, game exit, and
restart. It also checks that the bundled packs parse.
