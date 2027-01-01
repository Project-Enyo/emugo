<div align="center">
  <img src="logo.png" alt="EmuGo! logo" width="150">

  # EmuGo!

  A retro emulation frontend and home launcher for Android handhelds, inspired by the Analogue Pocket. Get it from [Releases](https://github.com/Project-Enyo/emugo/releases/latest).

  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.emugo.frontend%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FProject-Enyo%2Femugo%22%2C%22author%22%3A%22Project%20Enyo%22%2C%22name%22%3A%22EmuGo%21%22%7D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="56"></a>
</div>

<br>

EmuGo! is a quiet, controller-first launcher: a centered list on black, one white selection pill, and soft clicks instead of music. Point it at your ROMs folder and it shows the systems you actually have. Older handhelds and consoles run inside the app through its own Libretro host. Newer ones hand off to the standalone emulators you already use.

It runs on Android 10 and newer, on arm64 devices. The interface is available in English and German.

## Getting started

1. Install the APK from the latest release.
2. Pick your ROMs folder when asked. EmuGo! looks for EmulationStation-style system folders such as `gb`, `gba`, `snes` or `psx`, including nested ones.
3. Choose your controller layout (Nintendo, Xbox or PlayStation) and, if you like, make EmuGo! your home launcher.

Cores are downloaded the first time you start a game for a system.

## Game artwork and details

Open **Settings → Integrations → Game artwork and details** to enter your own TheGamesDB API key, an iiDB API key, or both. EmuGo! fetches the library in the background on Wi-Fi and stores downloaded artwork and metadata in the ROM folder's `emugo/metadata` directory. Keys stay in this device's app storage. You can search for a game manually or refresh cached results from the same page.

On widescreen handhelds, the selected game's cover and details can appear beside the game list. On handhelds with a second display, the selected game can appear there even when the primary side panel is off. Banners can appear behind the game list and pause menu; a custom wallpaper takes priority in the launcher. The pause menu uses the game's logo when one is available.

The highlighted game is fetched on demand when it is not cached. Whole-library fetching waits for Wi-Fi; on-demand fetching and manual refresh can use mobile data. When a host lends a game through local or online play, its cached details and artwork are sent with the game and saved in the guest's metadata cache.

## Systems

Every game starts in the first of these that is available:

1. the built-in emulator, when the system has one and it is turned on,
2. the first installed standalone app,
3. RetroArch, with the matching core.

Settings > Emulation > Built-in emulators turns the built-in emulators off for every system, and Built-in emulator per system overrides that for single systems. When a built-in core cannot start, the game moves on to the standalone app or RetroArch by itself. If nothing installed can play a system, EmuGo! names the app to install.

| System | Folder | Built-in core | Standalone app |
| --- | --- | --- | --- |
| Game Boy, Game Boy Color | `gb`, `gbc` | gambatte | |
| Game Boy Advance | `gba` | mGBA | |
| NES | `nes` | Nestopia | |
| Super Nintendo | `snes` | Snes9x | |
| Nintendo 64 | `n64` | parallel_n64 (angrylion software renderer) | Mupen64Plus FZ |
| Nintendo DS | `nds` | | melonDS |
| Virtual Boy | `virtualboy` | Beetle VB | |
| Pokémon Mini | `pokemini` | PokeMini | |
| Game & Watch | `gameandwatch` | Handheld Electronic (GW) | |
| Genesis, Master System, Game Gear, SG-1000 | `genesis`, `mastersystem`, `gamegear`, `sg-1000` | Genesis Plus GX | |
| Sega CD | `segacd` | Genesis Plus GX | |
| Sega 32X | `sega32x` | PicoDrive | |
| Saturn | `saturn` | | Yaba Sanshiro 2 |
| Dreamcast | `dreamcast` | | Redream, Flycast |
| PC Engine, PC Engine CD | `pcengine`, `pcenginecd` | Beetle PCE Fast | |
| Neo Geo Pocket (Color) | `ngp`, `ngpc` | Beetle NeoPop | |
| WonderSwan (Color) | `wonderswan`, `wonderswancolor` | Beetle Cygne | |
| Atari 2600, 7800, Lynx | `atari2600`, `atari7800`, `atarilynx` | Stella 2014, ProSystem, Handy | |
| ColecoVision | `colecovision` | Gearcoleco | |
| MSX | `msx` | blueMSX | |
| Arcade, Neo Geo, CPS1 to CPS3 | `arcade`, `fbneo`, `neogeo`, `cps1`, `cps2`, `cps3` | FinalBurn Neo | |
| DOS | `dos` | DOSBox Pure | |
| ScummVM | `scummvm` | ScummVM | ScummVM |
| PlayStation | `psx` | PCSX ReARMed | DuckStation |
| PSP | `psp` | | PPSSPP |
| PS2 | `ps2` | | NetherSX2 |
| PS3 | `ps3` | | aPS3e, RPCSX |
| PS Vita | `psvita` | | Vita3K |
| GameCube, Wii | `gc`, `wii` | | Dolphin |
| Wii U | `wiiu` | | Cemu |
| 3DS | `3ds` | | Azahar |
| Switch | `switch` | | Eden |
| Xbox 360 | `xbox360` | | aX360e |
| Xbox | `xbox` | | none for Android yet |

Discs, DS games, arcade sets and DOS archives are read in place, without copying them into the app. A .cue or .gdi brings its tracks along. Arcade clones find their parent set when it sits in the same folder. ScummVM games keep their own folder with a `.scummvm` file inside. MSX and ScummVM download libretro's system files once, like cores.

## Ports

Ports on the Home screen lists games that run natively from your own files. No game files are included: you need your own copy. Add game lists the published ports and installs the add-on app that runs one. Start it, and EmuGo! creates its folder and tells you what to copy there.

| Game | Folder | Files from | Runs on |
| --- | --- | --- | --- |
| Undertale | `ports/undertale` | the Windows or Linux version | [Butterscotch](https://github.com/ButterscotchRunner/Butterscotch) |
| Deltarune | `ports/deltarune` | the Windows version with chapter selection, tested with chapters 1 to 5 | [Butterscotch](https://github.com/ButterscotchRunner/Butterscotch) |
| Celeste | `ports/celeste` | the version with `FNA.dll`: Linux, or Windows with the `opengl` beta selected in Steam, and FMOD Engine, see below | .NET, [SDL](https://www.libsdl.org), [FNA3D](https://github.com/FNA-XNA/FNA3D), and [FMOD Engine](https://www.fmod.com) by Firelight Technologies Pty Ltd. from your own package |
| Stardew Valley | `ports/stardew` | version 1.6, tested with the Linux version | .NET, [SDL](https://www.libsdl.org) and [OpenAL Soft](https://openal-soft.org) |
| Hollow Knight: Silksong | `ports/silksong` | the Linux version, and Unity's Android package, see below | Unity 6, from your own package |
| Luka und das geheimnisvolle Silberpferd | `ports/luka` | the installer `Luka.exe`, or the folders `media` and `save` of the installed game | [ReLuka](https://codeberg.org/ReLuka/ReLuka-1) |
| Super Mario 64 | `ports/mario64` or `n64` | your ROM, US or Japanese version, as `.z64`, `.n64`, `.v64` or `.zip` | [Ghostship](https://github.com/HarbourMasters/Ghostship) |
| Animal Crossing: Wild World Deluxe | `ports/wildworld` or `nds` | your ROM, as `.nds` or `.zip` | [melonDS](https://github.com/melonDS-emu/melonDS) |

The first start copies the game files into the add-on. Silksong is too big for that: all but its small files are read where they are. Super Mario 64 is created from your ROM on the device at that point, which takes a moment, and Luka is unpacked from its installer. Saves are kept in `emugo/saves/<game>`, in the same format as on a computer, so you can bring a save along. Borders, the game menu and its shortcut, screenshots and play time work as in the built-in emulators.

EmuGo! looks for new versions of the add-ons along with its own updates and says when there is one. A port may bring its own cover and background; those of Luka and Super Mario 64 are made from your files when the game first starts.

Luka runs in 4:3 with the pictures of the original, as it was made in 2005. It is in German.

Stardew Valley can be played by touch, and by several people: up to four on one screen, for example on a TV, where Start on another controller joins, and with friends on other devices through Play together in the game menu, nearby or with a code. A farm needs a cabin for each guest; Co-op > Host starts one that has them.

In Animal Crossing: Wild World Deluxe, up to three friends can visit your town, nearby or with a code. Talk to the gatekeeper on the right to open your gate or to visit a friend; the friend codes are entered for you.

Celeste plays its sound with FMOD Engine, which the add-on does not contain. Download FMOD Engine 2.03.16 for Android yourself from [fmod.com/download](https://www.fmod.com/download), with a free account and under FMOD's terms, and put `fmodstudioapi20316android.tar.gz` unopened next to the game files.

Silksong is a Unity game, and the add-on contains nothing of Unity. Download Unity's Android package yourself, under Unity's terms, and put it unopened next to the game files: `UnitySetup-Android-Support-for-Editor-6000.0.61f1.pkg`, which Unity's [download archive](https://unity.com/releases/editor/archive) offers for version 6000.0.61f1 as Android Build Support for macOS or Linux. The first start takes what the game needs out of it. The game runs in 720p with the lowest graphics settings, which you can raise in its video options. It needs a device that can run 32-bit apps and is tested with a Qualcomm chip.

How the add-ons are built is described in [ports/README.md](ports/README.md).

## Your ROMs folder

Everything EmuGo! keeps lives next to your games, so syncing one folder carries your setup to another device.

```
ROMs/
├── bios/             optional BIOS files, see below
├── gb/ gba/ psx/ ... your games
├── ports/            your own PC games for the ports
└── emugo/
    ├── settings.json
    ├── saves/        battery saves, clocks, automatic states and per-game save folders
    ├── screenshots/
    └── cores/
```

Battery saves are written as soon as a game changes them, and again when EmuGo! goes to the background. Game Boy Color cartridge clocks are kept in a matching `.rtc` file. Automatic save states are off by default. The pause menu can turn them on or off for a single game, and Settings > Emulation resets all of those per-game choices at once.

Saves and states from RetroArch can be imported from Settings > Library.

### BIOS files

No BIOS is included. Put your own in `ROMs/bios/`:

| File | System |
| --- | --- |
| `gb.bin`, `gbc.bin`, `gba.bin` | Game Boy, Game Boy Color, Game Boy Advance boot intros |
| `ps1.bin` | PlayStation |
| `bios_CD_U.bin`, `bios_CD_E.bin`, `bios_CD_J.bin` | Sega CD |
| `syscard3.pce` | PC Engine CD |
| `lynxboot.img` | Atari Lynx |
| `7800 BIOS (U).rom` | Atari 7800 (optional) |
| `colecovision.rom` | ColecoVision |
| `bios.min` | Pokémon Mini (optional) |
| `neogeo.zip`, `pgm.zip` | Neo Geo and PGM arcade sets (or next to the games) |

Settings > Emulation > Boot intros skips the Game Boy and PlayStation intros again. Without `ps1.bin`, PlayStation games use the core's built-in open-source BIOS.

## Around the launcher

| Button | Action |
| --- | --- |
| D-pad | Move |
| A | Select |
| B | Back |
| R / RB | Infocenter |
| ZL/ZR, LT/RT | Jump through long lists |

The **Infocenter** shows Wi-Fi and Bluetooth status, volume, brightness, now-playing controls and your notifications.

While playing a built-in game, Start + Select opens the game menu. The shortcut can be changed in Settings > Controls. In PlayStation games, Emulation in this menu can also swap Cross with Circle and Square with Triangle for that game only.

**Screenshots** are taken from the pause menu and collected in an album on the Home screen. From the viewer you can delete or share them.

The Game Boy and Game Boy Color can use a green palette, a dot-matrix or LCD overlay, and frame blending, all under Settings > Emulation > Display modes. Consoles that were played on a television, such as the NES, SNES, Genesis, N64 and PlayStation, and arcade games get a CRT filter that looks like the glass of a real tube: scanlines that swell with brightness, red, green and blue phosphor stripes, coloured fringes and glow (simpler before Android 13). On the consoles it also lets colours bleed like a television did, so dithering turns into the shades and transparency it was drawn for. It can be turned off in the same place. Every system except the Game Boy and Game Boy Color scales to the largest picture that keeps its aspect ratio.

Interface sounds are short tones synthesized by the app itself, plus a recorded camera shutter and trash sound; Settings > System > Sounds turns them off.

Themes include Nord, Dracula, Catppuccin, Tokyo Night and others, plus TechDweeb wallpapers and custom backgrounds.

## RetroAchievements

Sign in under Settings > Integrations > RetroAchievements. Achievements work for every built-in system in softcore mode:

- unlock, leaderboard and mastery notifications, which can be turned off
- an Achievements page in the pause menu
- rich presence on your RetroAchievements profile

Home > RetroAchievements opens your profile inside EmuGo!, with your points and per-game progress. Press X to reload it. Press Start on a game to launch it from your library.

## Discord

Settings > Integrations > Discord shows what you are playing on your Discord profile, including the RetroAchievements status line and the game's icon. Without one from RetroAchievements, it is the cover from iiDB or TheGamesDB.

Android games started from EmuGo! and games it opens in RetroArch or a standalone emulator such as Dolphin are shown too, until you return to EmuGo!. Apps count as games when Android says so or when you choose "Mark as game" in their Select menu. Games opened on the second screen are not shown.

Sign-in uses OAuth2 with PKCE, so the app holds no client secret. If you build EmuGo! under your own Discord application, enable Public Client and add this redirect URI in the developer portal:

```
http://127.0.0.1:53134/callback
```

## Building

You need the Android SDK and Java 17 or newer. On the first build Gradle installs the matching SDK platform, NDK and CMake by itself.

```sh
./gradlew :app:assembleDebug
```

Discord support needs the Discord Social SDK, which is not part of this repository. Unpack it once with `sh scripts/prepare-discord-sdk.sh /path/to/DiscordSocialSdk.zip`. Builds without it work, just without Discord.

Release builds are signed with credentials from the environment, never from files in the repository:

```sh
SIGNING_KEYSTORE=/path/to/keystore.jks \
SIGNING_STORE_PASSWORD=... \
./gradlew :app:assembleRelease
```

`SIGNING_KEY_ALIAS` defaults to `upload`, and `SIGNING_KEY_PASSWORD` to the store password. The signed APK is written to `app/build/outputs/apk/release/app-release.apk`.

Interface text lives in `app/src/main/res/values/strings.xml`, with the German translation in `values-de/strings.xml`.

## Syncing

EmuGo! works well with [Syncthing](https://play.google.com/store/apps/details?id=com.github.catfriend1.syncthingandroid). Share the whole ROMs folder, `emugo/` included, and your library, saves and settings follow you between devices. Settings > Integrations > Syncthing shows its status.

`settings.json` holds your RetroAchievements login token, so only share the folder with devices you trust.

## Known limits

- The built-in host draws in software only. N64 uses a software renderer and does not reach full speed in every game; Saturn, Dreamcast and PSP go to a standalone app or RetroArch.
- Only the first controller is connected to the built-in host.
- Standalone emulators decide for themselves how they handle launch requests, so some versions may not open games directly.

## License

EmuGo! is released under the MIT License. It includes rcheevos and Tabler Icons (MIT), mGBA for two-GBA link play (MPL 2.0, source in `app/src/main/cpp/third_party/mgba`) and the Nunito font (SIL OFL 1.1). The TechDweeb wallpapers are included with permission. Libretro cores are downloaded separately and keep their own licenses. Third-party notices are in [`notices/`](notices/) and on the OSS licenses page inside the app.
