# JernClient Premium (foundation build)

Fabric client mod for **Minecraft 1.21.11**. One edition, every implemented feature included.

## Build
1. Install JDK 21.
2. In this folder run `gradle wrapper --gradle-version 9.2.1` once (or copy the `gradle/` folder and
   `gradlew` scripts from the official Fabric example mod), then:
   `./gradlew build`  (Windows: `gradlew.bat build`)
3. The jar is `build/libs/jernclient-premium-1.0.0.jar` (ignore the `-sources` jar).

## Run
* **Vanilla Fabric:** put the jar and Fabric API (0.141.1+1.21.11) in `.minecraft/mods`.
* **Lunar Client:** choose 1.21.11, open the Fabric mods / Versions page in the launcher and drag
  the jar in. Fabric API is bundled by Lunar's Fabric add-on.
* Open the GUI with **Right Shift** (rebind in GUI > Config).

## Controls
* Left-click module: toggle. Right-click: settings and key bind.
* Drag panel header: move. Arrow or right-click header: collapse. Mouse wheel: scroll.
* Settings are saved automatically to `config/jernclient/`.

## Where Minecraft-version-specific code lives
* `gui/Gfx.java`: all drawing calls (fill, text, texture).
* `gui/ClickGuiScreen.java`: the 1.21.9+ input signatures (Click, KeyInput, CharInput).
* `JernClient.java`: HUD registration (HudElementRegistry).

## v4 additions
* Settings card (right-click a module): switches, dropdowns, sliders, color pickers, key bind, Copy/Paste Config.
* Freecam (default key U), Custom Crosshair, Low Health Warning, Storage ESP and Block Finder outlines/tracers.
* Themed connecting screen and window/taskbar icon.
* Base Finder, Storage ESP, Block Finder and their outlines/tracers run in singleplayer worlds only.

## v5 additions (all gameplay modules are singleplayer-only)
Movement: Sneak, Auto Walk, Auto Jump, Speed, Fly, Spider, Jesus, Air Stuck.
Combat: Kill Aura (hostile mobs, never players), Auto Totem.
Render: ESP, Item ESP, Tracers, Trajectories, Fullbright.
Visuals: Custom Fov, Block Overlay, Target ESP, Color Grading, Jump Circles.
