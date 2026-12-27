# Inverted Null (HMB-Re)

A mod for Minecraft 1.20.1 / Forge 47. Install it on both the client and the server.

[CurseForge](https://www.curseforge.com/minecraft/mc-mods/inverted-null)

## Contents

- **Inverted Null** — a boss that treats every living thing around it as an enemy. Ordinary attacks do not get through. It answers illegitimate ones, such as `/kill` or being removed, with a *force attack*, which erases every creature nearby except players. Mobs of other mods that were erased this way do not appear again until the game is restarted.
- **Bane of Null / Null Protection** — enchantments to stand against the Null. Found at the enchanting table, in chests and in librarian trades.
- **OVERRIDE** — a sword that erases its target. Hold right click to unfold a space, and release to erase everything inside it. Press Space once while hovering over the item to toggle the thorough search, which also erases what keeps being revived and bosses without a body. Press Space repeatedly and quickly for the deepest search (purple), which also traces whatever remakes the body; this is heavy. Press once more to return to the thorough search.
- **FIREWALL** — protects the player from every attack while worn on the chest, and lets them fly.

Most items can be found in the "HMB" creative tab.

## Summoning the Inverted Null

Rename any item to the following on an anvil and drop it. The Null appears where it lands, and one item is consumed.

```
'; SUMMON NULL; --
```

In creative mode it can also be summoned with a spawn egg.

- When the cyberspace suddenly expands, every non-hostile vanilla mob within range **dies, including pets and villagers**.
- While a Null is present, `doMobSpawning` is set to `false`. It is restored once the Null is gone.
- After defeating a player who fought fairly, the Null leaves. It does not leave if that player nullified its attacks or attacked by illegitimate means.
- Whoever attacks by illegitimate means is targeted first. Players in creative mode are targeted too if they attack.
- The **Debug Null** is a Null at full strength from the start, meant for testing your strength. It can only be summoned with its creative spawn egg. **Nothing but OVERRIDE can remove it**, so do not summon it in a world where you would not want it to stay.

## Technical notes

This mod does a few things that are unusual for a mod. This is what they are and why they are there.

- **Erasing works in memory only.** OVERRIDE and the force attack do not modify or delete the files of other mods. Their effect on another mod ends when the game is restarted; creatures that were erased from a world stay erased.
- **Java agent.** If JDK 17 or later is installed, the mod finds it at startup and uses it to strengthen its defense against other mods that remove or disable its entities. It briefly starts the JDK as a separate process, which attaches this mod's own jar to the running game as a Java agent. No launch arguments are needed, nothing is downloaded, and the mod works without a JDK.
- **Loaded classes are changed in memory.** To keep its own entities from being removed, and to carry out an erasure, the mod changes the bytecode of loaded Minecraft and mod classes, through a ModLauncher plugin and the Java agent. If another mod already holds a Java `Instrumentation` instance, this mod may use that one instead of starting a JDK. The files on disk are not changed, and everything is undone by closing the game.
- **The jar is in use while the game runs.** On Windows, this mod's own jar cannot be deleted or overwritten during the game. This keeps other mods from deleting it. Close the game before updating or removing the mod.

## Configuration

Mods screen → Inverted Null (HMB-Re) → Config

## Building

```
./gradlew build
```

Requires Java 17. The jar is written to `build/libs/`.

## License

**All Rights Reserved** — Copyright © 2026 man10. All Rights Reserved.

You may download the mod from its official pages, and install and play it. No permission is granted to copy, modify, or distribute this work without explicit permission.

This applies to everything in this repository and in the released jar (source code, textures, models, sounds, texts and so on), except the font listed below. The full text is in [LICENSE](LICENSE).

### Bundled font (not covered by the license above)

| | |
|---|---|
| Font | [UDEV Gothic](https://github.com/yuru7/udev-gothic) 35NFLG Italic (`udevgothic35nflg-italic.ttf`, unmodified) |
| Copyright | Copyright (c) 2022 Yuko OTAWARA. with Reserved Font Name "UDEV Gothic" |
| License | [SIL Open Font License 1.1](https://scripts.sil.org/OFL) |

Only the SIL Open Font License 1.1 applies to this font, and anyone may use and redistribute it under its terms. The copyright notices of its source fonts (JetBrains Mono, BIZ UDGothic, Nerd Fonts) and the full license text are in [udevgothic-license.txt](src/main/resources/assets/hmbre/font/udevgothic-license.txt).
