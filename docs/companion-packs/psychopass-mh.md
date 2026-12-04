# PSYCHO-PASS: Mandatory Happiness: companion pack

* Game: Steam app **522880**, Unity 5.4 (Mono), executable **PSY.exe**
* Pack: `app/src/main/assets/companion_packs/psychopass-mh/pack.json`
* Status: **layout done, addresses not calibrated yet**

**Check this first on the Thor, before calibrating:** launch the game with the uncalibrated pack.
The bottom screen should show **NOT CALIBRATED** with the line *"memory of PSY.exe (pid …) is
readable"*. That confirms the riskiest part, Android letting GameNative read the game's memory,
before you spend time in Cheat Engine. If it says *"cannot open memory of pid …"* instead, stop and
send me that line.

PSYCHO-PASS has no HP. The pack uses the player's Psycho-Pass instead:

| Bottom screen | Meaning | "Damage" | "Healing" |
|---|---|---|---|
| **Crime Coefficient** bar, 0–300, markers at 100 (Paralyzer) and 300 (Lethal) | how close the player is to being a latent criminal | stressful choices raise it | supplements and counselling lower it |
| **Hue** (raw number for now) | stress colour | clouds | clears |

The thresholds come from the series' Dominator (100 and up: Paralyzer, 300 and up: Lethal
Eliminator). Calibration will show whether the game stores the coefficient as a number at all, or
only the Hue level. If it is only the Hue, the bar switches to the Hue value and the `swatch`
widget gets one colour band per level.

## 1. Find the values (Windows PC, Cheat Engine 7.5+)

The Thor runs the same Steam build, so addresses found on the PC carry over.

1. Start the game and load a save at a point where you can make a choice that clouds the Hue, and
   where you can then take a supplement or go to counselling.
2. In Cheat Engine, open **PSY.exe**. Then enable **Mono → Activate mono features**.
3. Find the Crime Coefficient:
   * If the game shows the number, run **Exact value** scans for it (try *4 Bytes*, then *Float*).
   * If it only shows a colour, run an **Unknown initial value** scan. Then alternate:
     after a bad choice, scan **Increased value**; after a supplement, scan **Decreased value**;
     with nothing changed, scan **Unchanged value**.
   * When a few addresses remain, change one and check the in-game Psycho-Pass display.
4. Optional but useful: right-click the address, choose **Find out what accesses this address**,
   and open the instruction in **Mono → Dissect mono**. That gives the class and field name
   (for example `PlayerStatus.crimeCoefficient`), which helps if a later game update breaks the pointer.
5. Right-click the address and choose **Pointer scan for this address**. Use max level 5 and max
   offset 0x1000. Prefer results based on `mono.dll` or `PSY.exe`.
6. Restart the game, find the value again, and in the pointer-scan window use **Rescan memory** with
   the new address. Repeat once more. Keep a short chain that survives every restart.
7. Do the same for Hue if it is a separate value.
8. Write the pin for this build: `python3 tools/companion-test/pe_stamp.py "<Steam>/steamapps/common/<game folder>/PSY.exe"`.

## 2. Fill in the pack

In `pack.json`, for each value:

```jsonc
"crimeCoefficient": {
  "type": "i32",                      // or "f32"
  "valid": [0, 999],
  "address": { "module": "mono.dll", "offset": "0x<base offset>", "chain": ["0x<Offset 0>", "0x<Offset 1>", "..."] }
}
```

Use the pointer-scan columns from left to right: base module, base offset, then Offset 0, 1, and so on.
Add the pin under `game`: `"build": { "peTimestamp": "0x........" }`.

To try it on the Thor without rebuilding GameNative, put the file here:

```
adb push pack.json /sdcard/Android/data/app.gamenative/files/companion_packs/psychopass-mh/pack.json
```

That copy replaces the bundled pack the next time the game starts. When it works, commit the values
into the bundled pack too.

## 3. Acceptance test on the Thor

In the container settings, leave the external-display swap and the external-display input mode
**off**. Then launch the game from GameNative.

| # | Step | Expected on the bottom screen |
|---|------|-------------------------------|
| 1 | Launch, stay on the title screen | Badge **WAITING** or **LIVE**. Values `--`, or greyed with "not readable right now". |
| 2 | Load the save | **LIVE**; the coefficient matches the game's own display |
| 3 | Make a stressful choice ("damage") | Bar rises, red flash, number matches the game |
| 4 | Take a supplement / counselling ("heal") | Bar falls, green flash, number matches the game |
| 5 | Open and close menus, change scenes | Values stay correct. A brief grey-out during loads is fine; wrong numbers are not. |
| 6 | Quit to desktop from the game, then relaunch from GameNative and load the same save | Values grey out (game not running), then **LIVE** with the right value |

If step 2 never turns LIVE, the line at the bottom of the screen says why. "build mismatch" means
the game was updated, so redo the pointer scan. A value that stays grey while you play means its
pointer chain breaks on the Thor, so pick a different chain from the pointer-scan results.
