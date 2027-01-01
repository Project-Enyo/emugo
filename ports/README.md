# Ports

Each port is an app of its own that EmuGo! installs and starts. That keeps EmuGo! small, and keeps engines under other licences out of its APK.

| Folder | Contents | Licence |
| --- | --- | --- |
| `common` | file import, save syncing and the link to EmuGo!'s game menu, shared by all ports; screen, controller and sound for those that use SDL | MIT, like EmuGo! |
| `../shared` | EmuGo!'s look, used by the app and the add-ons | MIT |
| `demo` | a spinning cube, the template for new ports that use SDL | MIT |
| `undertale` | an Android host for [Butterscotch](https://github.com/ButterscotchRunner/Butterscotch), which is included as a submodule | AGPL-3.0, see `undertale/LICENSE` |
| `deltarune` | the same host for Deltarune, with the Butterscotch and the shared code in `undertale` | AGPL-3.0, see `undertale/LICENSE` |
| `celeste` | an Android host that runs the game's own `Celeste.exe` with .NET, on SDL, [FNA3D](https://github.com/FNA-XNA/FNA3D) and [MojoShader](https://github.com/icculus/mojoshader), included as submodules | MIT; it contains nothing of FMOD Engine, which players download themselves |
| `stardew` | an Android host that runs the game's own `Stardew Valley.dll` with .NET, on SDL, OpenAL Soft and [LZ4](https://github.com/lz4/lz4), included as submodules | MIT |
| `silksong` | an Android host that runs the player's own copy of Hollow Knight: Silksong on Unity's Android player, which comes from a package that players download themselves; [R8](https://r8.googlesource.com/r8) converts its Java part on the device | MIT, R8 is BSD-3-Clause; it contains nothing of Unity or the game |
| `luka` | an Android host for [ReLuka](https://codeberg.org/ReLuka/ReLuka-1), a rewrite of the engine of Luka und das geheimnisvolle Silberpferd, included as a submodule; the button symbols are Xelu's, CC0 | our part is MIT |
| `mario64` | an Android host for [Ghostship](https://github.com/HarbourMasters/Ghostship), included as a submodule | MIT |
| `wildworld` | an Android host for the Nintendo DS emulator [melonDS](https://github.com/melonDS-emu/melonDS), included as a submodule, made to run Animal Crossing: Wild World; `handheld.patch` moves its renderer to OpenGL ES | GPL-3.0 |
| `sdl` | [SDL](https://github.com/libsdl-org/SDL), a submodule used by all ports but Undertale and Deltarune | zlib |
| `openal` | [OpenAL Soft](https://github.com/kcat/openal-soft), a submodule used by Stardew Valley as a library of its own | LGPL-2.0-or-later |

EmuGo! and an add-on only talk through intents: EmuGo! starts it above `PortHostActivity`, the add-on opens `PortMenuActivity` for the game menu and gets the choice back as a result. Code from an engine never goes into `shared` or the app.

No port contains game files, and none may ever be added to this repository or to a release. Wild World comes with a few pictures of its own that show Nintendo's artwork; they are listed below and are the only exception.

## Building

```sh
git submodule update --init --recursive --depth 1
./gradlew :ports:undertale:assembleRelease :ports:deltarune:assembleRelease :ports:celeste:assembleRelease :ports:stardew:assembleRelease :ports:silksong:assembleRelease :ports:luka:assembleRelease :ports:mario64:assembleRelease :ports:wildworld:assembleRelease
```

Building Celeste also needs FMOD Engine for Android, for its headers and to link to it. It is not part of this repository. Download it from [fmod.com/download](https://www.fmod.com/download) with an account of your own (2.03.16, the version that the add-on accepts) and unpack it once:

```sh
mkdir -p .local-sdk/fmod
tar -xzf fmodstudioapi20316android.tar.gz -C .local-sdk/fmod --strip-components=1
```

The APK contains none of it: at the first start `FmodPackage` takes the two libraries out of the same archive, which players put next to their game files, and `org.fmod` is EmuGo!'s own code for what these libraries ask Android through Java. The .NET runtime is downloaded by the build and checked against a fixed checksum.

Silksong needs the [.NET SDK](https://dotnet.microsoft.com/download) 10 for its C# half: `dotnet` in the `PATH` or in `~/.dotnet`, or its path in the variable `DOTNET`.

Super Mario 64 and Luka need CMake 3.31.6 from the Android SDK, and their first build downloads the libraries that Ghostship and ReLuka use.

An add-on only starts when it is signed with the same key as EmuGo! itself.

## Ports that use SDL

`common/src/main/cpp` is the native half of `SdlPortActivity`: `video.c` is SDL's screen and controller, `audio.c` its sound, and `host.c` the game's thread and life cycle. `sdl.cmake` builds SDL with them. A port adds a function `port_main()` that starts its game, and an activity that says which files the game needs.

Fingers arrive as SDL's touch events, or in `port_touch()` if the port has one. Several people at one screen: `players()` in the activity says how many controllers the game tells apart; without it every controller is the first one.

`dotnet.c`, `dotnet.cmake`, `dotnet.gradle` and `DotnetPortActivity` add .NET's Mono runtime for games written in C#: Celeste and Stardew Valley.

A game that draws with Vulkan calls `port_vulkan()` before it opens its window, makes its surface on `port_screen()`, and calls `port_presented()` after each picture. A game made for one shape of screen says so in `screenShape()`; EmuGo!'s border fills the rest.

### Several devices

EmuGo! connects devices and carries the UDP packets of a game between them. A port takes part with `.together(port)` in the app's `Ports.java`, or `.together(port, players)` if more than two can play, and the `INTERNET` permission in its manifest. `port_player()` tells the game who it is: the host's game listens on 127.0.0.1 at that port, a guest's sends to it there. The host sees each guest as a sender with a port of its own. With `.joinsInGame()` a guest can also join from inside the running game. `port_play_together()` opens the menu for it. `port_role()` says whether the player is about to host or to be a guest, and the menu then offers only that. `demo` shows it in a few lines: press A.

A game that has to go on behind EmuGo!'s menu while others play returns true in `worksUnseen()`. `PlayingTogetherService` then keeps Android from slowing it down.

## How Wild World runs

The game itself runs in melonDS, with its recompiler for ARM64. The build copies melonDS's source and applies `wildworld/src/main/cpp/handheld.patch` to the copy, so the submodule stays as it is. `game.cpp` runs the console, `screens.cpp` arranges its two screens on one or two displays, and `platform.cpp` is what melonDS asks of the system. The console's firmware is generated and kept beside the save.

At the first start the game stands still in the black before the title, while the add-on measures how large a picture the device can draw. The size never changes after that.

A visit to another town is the game's own online mode. `wfc.cpp` has the few servers it needs, which run on the host's device, and `net.cpp` the network between the consoles, with nothing behind it. `visit.cpp` connects that with EmuGo!, takes the questions about it out of the gatekeeper's texts, and gives everybody a friend code and enters those of the others. `caution.cpp` draws the screen that comes after a lost connection.

`handheld.profdata` tells the compiler which code runs most, which makes the game faster. After larger changes to the code it can be made anew, though an old one does no harm:

1. Build with `-PcountCalls`, and with `debuggable true` for the release build in `build.gradle`, and play for a minute or two. The log says `Calls: 0` each time the counts are written.
2. `adb exec-out run-as org.emugo.port.wildworld cat files/saves/calls.profraw > calls.profraw`
3. `llvm-profdata merge -o ports/wildworld/src/main/cpp/handheld.profdata calls.profraw`, with the one from the NDK
4. Delete `calls.profraw` on the device, and take `debuggable` out again.

Pictures in `wildworld/src/main/assets` that are not our own:

- `icons`: item icons from [Nookipedia](https://nookipedia.com/wiki/Category:New_Horizons_inventory_icons), artwork by Nintendo
- `title.png`: made after Nintendo's logo of the game; `deluxe.png` is ours
- the pictures in `emugo`: that logo, and the running game
- the X and Y buttons in `ui`: [Kenney](https://kenney.nl), CC0

## Adding a port

`demo` is a complete port of an ordinary SDL program and needs no game files. To start from it:

1. Copy `demo` to a folder with your port's name, and replace `demo` in `build.gradle`, `AndroidManifest.xml`, `CMakeLists.txt`, the Java package and the library name.
2. Replace `cube.c` with your engine. Rename its `main()` to `port_main()`, or call it from there. Use `port_sdl(... AUDIO)` for sound through SDL, and drop `port_audio_pause()` and `port_audio_end()` from your code then.
3. In the activity, name a file that marks the game's folder, say which files are needed, and pass the save folder to the engine in `environment()`.
4. Add the module to `settings.gradle`, the port to `PORTS` in the app's `Ports.java`, its package to `<queries>` in the app's manifest, and a guide that tells players which files go where to both `strings.xml`.

The game runs in the folder of the player's files, copied into the add-on. Whatever it writes to the save folder ends up in `emugo/saves/<title>`. EmuGo!'s menu, borders, screenshots, rumble and the Home button work without further code.

### Cover, background and texts

EmuGo! shows what the game databases know about a game. A port can say it better in `src/main/assets/emugo/info.json`:

```json
{
  "title": "…",
  "cover": "https://example.org/cover.png",
  "banner": "generated",
  "description": { "en": "…", "de": "…" },
  "developer": "…", "publisher": "…", "date": "2005", "genre": "…", "players": "1"
}
```

`cover`, `logo` and `banner` replace the pictures of the databases, the texts only fill gaps, and everything is optional. A picture is a link, which each device loads by itself, the path of a file in the add-on's assets, or `generated`. For the last, `artwork()` in the activity draws it from the player's own files when the game starts, and it is kept in `emugo/metadata` until there is a new version of the add-on. Discord loads pictures by link only: `coverLink` gives it one if `cover` is a file; Wild World's is in `website/static/ports`. Never put a picture from a game into this repository or an APK. The pictures listed under Wild World are the one exception.

EmuGo! only starts add-ons that are signed with its own key, as it lends them the whole ROMs folder. A port by someone else therefore has to become part of this repository; for trying it out, build EmuGo! and the port with a key of your own.

## How Celeste runs

`celeste/src/main/cpp` starts .NET's Mono runtime inside the app and hands it the player's unchanged `Celeste.exe`. `pinvoke.c` answers the game's native calls: SDL and FNA3D are built in, `fmod.c` translates the FMOD 1.10 calls the game was made for to FMOD 2.03, and `steam.c` stands in for Steam. `ConsoleText` and `ConsoleMenus` change the add-on's copy of the game so that it speaks of a console and its menus have no Exit and no PC display settings. .NET cannot start twice in a process, so the add-on ends its process after each game.

## How Stardew Valley runs

The same way, with the player's unchanged `Stardew Valley.dll`. In `stardew/src/main/cpp`, `native.c` answers its native calls, `gl.c` turns the desktop's OpenGL into OpenGL ES 3, and `menus.c` changes a few menus in memory: no Exit, no window settings, and the on-screen keyboard also for a finger. `touch.c` makes a mouse and a stick of the fingers. `together.c` opens the host's farm and shows its cabins to the guest; the rest is the game's own LAN mode. `splitscreen.c` hands controllers to the game's own split screen.

## How Deltarune runs

Deltarune is one GameMaker program for the chapter selection and one for each chapter. They start each other with `game_change()`, which Butterscotch answers by loading the other file; all of them use the same saves.

The port shares Butterscotch and `undertale/src/butterscotch`, its Android half, with Undertale. `deltarune/src/main/cpp/deltarune.cmake` hooks into Butterscotch's own build file, so the submodule stays as it is. It adds two things: `video.c` plays the game's films with Android's decoders, and `menus.c` takes End Program and Quit out of the menus, by turning around the game's own questions whether it runs on a console.

## How Silksong runs

The game was made with Unity 6000.0.61f1 for Linux, and all its code is C#. So it runs on Unity's own Android player of the same version, without emulation. Unity runs C# as it is only on 32-bit Android, which is why the add-on is 32-bit.

Neither the repository nor the add-on contains anything of Unity. At the first start `UnityPackage` takes the player out of the Android package that players download from Unity, turns its Java part into a dex file with D8, and changes two places in that copy of `libunity.so`: it accepts files made for Linux, and looks for the game's big files in a folder. `GameData` then puts the small files of the game into an archive that stands in for the APK of a Unity game, with Android's version of Unity's C# modules.

`SilksongActivity` answers Unity's questions for its paths. The big files, 9 GB, stay in the ROMs folder, where Android gives an app no paths: `silksong.c` redirects Unity's calls to `open()` and `stat()` for them to the files that EmuGo! lends.

`managed` is a small C# library that the game loads as one of its own. `Pad.cs` hands it the controller, rumble and the resolution, and `Menus.cs` leaves out what makes no sense on a handheld: Quit, the keyboard and the display settings. `Memory.cs` makes the game drop the textures of old areas between scenes when memory is short, which it does not notice by itself. It is compiled against `managed/stubs`, which only name the few classes that it uses.

## How Luka runs

ReLuka is written for SDL 3 and Vulkan. `luka/src/main/cpp/sdl3` offers it the part of SDL 3 that it uses, on top of the SDL that all ports share. The build applies `original.patch` to a copy of ReLuka: the submodule stays as it is. The patch leaves out what ReLuka added to the look of the game (its own title, intro and end cards, the tools that Luka builds, ambient occlusion and the wide view), lays the display out for 4:3 again, and lets the game run with Vulkan 1.1 and lose its screen to the game menu.

The game comes as an installer made with NSIS 2. `Installer` unpacks it on the device, with a decoder of its own, as NSIS changed Deflate a little. After changing the patch, build again; for a new version of ReLuka, move the submodule and see whether the patch still applies.

## How Super Mario 64 runs

The add-on contains no part of the game. EmuGo! looks for the ROM in `ports/mario64` and then in `n64`, and recognises it by the checksum in its header, whatever its name and byte order. At the first start `ExtractProvider` runs Ghostship's extractor, Torch, in a process of its own and creates `sm64.o2r` inside the add-on. That happens again for another ROM or when an update brings new recipes.

Ghostship's own build file builds the app. `mario64/src/main/cpp/cmake/SDL2Config.cmake` hands it our SDL and works around a class name that Ghostship and Torch both use.

Ghostship's own achievements are left out: `cmake/no_achievements.cmake` swaps their sources for `achievements.cpp`. So is its menu: `main.c` takes the Select button out, and `no_menu.cpp` closes what an earlier version left open.

On Mario's face in the title screen a finger is the hand. `face_touch.cpp` does that: `cmake/face_touch.cmake` makes the linker send the game's calls into the code of the face through it.

## Releasing

EmuGo! downloads add-ons from the GitHub release with the tag `ports`, under the name `EmuGo-<title>-<version>.apk` (GitHub turns spaces into dots), where the version is the add-on's `versionCode`. Mark that release as a pre-release: the updater treats the newest regular release as a new EmuGo! version. For an update, raise `versionCode` in the port's `build.gradle` and add the new APK to the release: EmuGo! finds it by itself, with the check for its own updates, and offers it. Raise the version in `Ports.java` as well only if EmuGo! cannot start the older add-on any more; it then has to be updated before the game starts. Keep the APK with that version in the release.
