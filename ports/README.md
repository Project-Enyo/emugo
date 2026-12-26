# Ports

Each port is an app of its own that EmuGo! installs and starts. That keeps EmuGo! small, and keeps engines under other licences out of its APK.

| Folder | Contents | Licence |
| --- | --- | --- |
| `common` | file import, save syncing and the link to EmuGo!'s game menu, shared by all ports | MIT, like EmuGo! |
| `../shared` | EmuGo!'s look, used by the app and the add-ons | MIT |
| `undertale` | an Android host for [Butterscotch](https://github.com/ButterscotchRunner/Butterscotch), which is included as a submodule | AGPL-3.0, see `undertale/LICENSE` |
| `celeste` | an Android host that runs the game's own `Celeste.exe` with .NET, on [SDL](https://github.com/libsdl-org/SDL), [FNA3D](https://github.com/FNA-XNA/FNA3D) and [MojoShader](https://github.com/icculus/mojoshader), included as submodules | MIT; it links FMOD Engine, which has its own licence |

EmuGo! and an add-on only talk through intents: EmuGo! starts it above `PortHostActivity`, the add-on opens `PortMenuActivity` for the game menu and gets the choice back as a result. Code from an engine never goes into `shared` or the app.

No port contains game files, and none may ever be added to this repository or to a release.

## Building

```sh
git submodule update --init --depth 1
./gradlew :ports:undertale:assembleRelease :ports:celeste:assembleRelease
```

Celeste also needs FMOD Engine for Android, which is not part of this repository. Download it from [fmod.com/download](https://www.fmod.com/download) with an account of your own (built with 2.03.16) and unpack it once:

```sh
mkdir -p .local-sdk/fmod
tar -xzf fmodstudioapi20316android.tar.gz -C .local-sdk/fmod --strip-components=1
```

Read FMOD's licence before you pass on an APK that contains it. The .NET runtime is downloaded by the build and checked against a fixed checksum.

An add-on only starts when it is signed with the same key as EmuGo! itself.

## How Celeste runs

`celeste/src/main/cpp` starts .NET's Mono runtime inside the app and hands it the player's unchanged `Celeste.exe`. `pinvoke.c` answers the game's native calls: SDL and FNA3D are built in, `video.c` is SDL's screen and controller, `fmod.c` translates the FMOD 1.10 calls the game was made for to FMOD 2.03, and `steam.c` stands in for Steam. .NET cannot start twice in a process, so the add-on ends its process after each game.

## Releasing

EmuGo! downloads add-ons from the GitHub release with the tag `ports`, under the name `EmuGo-<title>-<version>.apk`, where the version is the add-on's `versionCode`. Mark that release as a pre-release: the updater treats the newest regular release as a new EmuGo! version. For an update, raise `versionCode` in the port's `build.gradle` and the version in `Ports.java`.
