# Third-party components

Preserve upstream copyright, license and notice files when distributing this project.

| Component | Location/source | Role |
| --- | --- | --- |
| SDL3 and sdl2-compat | [RotatingArtDev/SDL](https://github.com/RotatingArtDev/SDL), [sdl2-compat](https://github.com/libsdl-org/sdl2-compat) | Android rendering/input host and SDL2 ABI compatibility for FNA |
| FNA3D | `external/FNA3D`, RotatingArtDev/FNA3D | Android graphics backend |
| Theorafile | [FNA-XNA/Theorafile](https://github.com/FNA-XNA/Theorafile), Android arm64 [binary from RotatingartLauncher](https://github.com/FireworkSky/RotatingartLauncher/blob/c51587113615f5ff7032c954aad87aef9b7aadfa/app/src/main/jniLibs/arm64-v8a/libtheorafile.so) | FNA video decoding |
| Theorafile for the ARMv7 native build | [FNA-XNA/Theorafile at 70fef0f](https://github.com/FNA-XNA/Theorafile/tree/70fef0f8f38727da61039a23c7003f481f583e1c/licenses) | Theorafile (zlib) and its bundled Ogg, Vorbis and Theora codecs (BSD) |
| FAudio | `external/FAudio`, RotatingArtDev/FAudio | Android audio backend |
| Mesa Turnip | Mesa 26.3.1, [ARM64 KGSL build](https://github.com/nihui/mesa-turnip-android-driver/releases/tag/26.3.1), SHA-256 `51359de97f41ef18d6c137a99e26b059cd115e45ee35f09030fa9c20af3bef8f` | Experimental Adreno Vulkan driver, MIT license in assets/turnip/mesa-license.txt |
| Adreno Tools and liblinkernsbypass | bylaws/libadrenotools 8fae8ce and its pinned dependency | Android GPU driver selection, BSD-2-Clause in assets/turnip/adrenotools-license.txt |
| dotnethost | `android/native/dotnethost` | hostfxr adapter |
| .NET 10 runtime | Microsoft.NETCore.App.Runtime.android-arm64 10.0.16 (NuGet) | Android CoreCLR with package license and notices, patched Android crypto library rebuilt from dotnet/runtime v10.0.16 |
| .NET 11 runtime | Microsoft.NETCore.App.Runtime.android-arm64 and android-arm 11.0.0 (NuGet) | Android CoreCLR, includes package license and notices |
| MonoMod and Mono.Cecil | `external/monomod` | Prebuilt Android runtime patch dependencies |
| Bergamot Translator | [Mozilla, revision 4917c11](https://github.com/mozilla/bergamot-translator/tree/4917c11), `@browsermt/bergamot-translator` 0.4.5 | Offline translation workers and WASM. MPL-2.0 and source information are packaged in `assets/translation/`. Language models, dictionaries and the Chinese policy are separate downloads, not part of the APK. |
| Gson | [Google Gson 2.11.0](https://github.com/google/gson/tree/gson-parent-2.11.0) | Strict correction snapshot parsing; Apache-2.0. |
| Apache Commons Compress | Gradle version catalog | Archive reading and validation; Apache-2.0 |
| XZ for Java | Gradle version catalog | Runtime archive extraction; Public Domain / 0BSD |
| AndroidX & Jetpack Compose (Material 3, Activity Compose, Fragment, DocumentFile) | Gradle version catalog | Native Android launcher UI and storage access; Apache-2.0 |
| Android Games Frame Pacing (Swappy) | Gradle version catalog (`androidx.games:games-frame-pacing`) | Native frame pacing on Android; Apache-2.0 |
| ZXing Core | Gradle version catalog (`com.google.zxing:core`) | Offline QR code generation for modpack share codes; Apache-2.0 |
| SteamKit2 3.5.0 | [SteamRE/SteamKit](https://github.com/SteamRE/SteamKit/tree/3.5.0), NuGet | Managed Steam authentication and content transport; LGPL-2.1-only; unmodified dynamically loaded assembly (`assets/licenses/steamkit-license.txt`) |
| System.IO.Hashing | NuGet, .NET runtime libraries | GOG resource ZIP CRC verification; MIT |
| Arm ASTC Encoder 5.7.1 | [Arm](https://github.com/ARM-software/astc-encoder/tree/0affb51aaf0e0de3a8b038fa32487d59754a1eed) | Optional GLES texture memory saving. Apache-2.0 license ships in the APK at `assets/licenses/astcenc.txt`. |
| protobuf-net / ZstdSharp.Port | SteamKit2 NuGet dependencies | Steam protocol serialization / content decompression; upstream package licenses apply |
| Pixelarticons 2.4.2 | [Gerrit Halfmann / Pixelarticons](https://github.com/halfmage/pixelarticons/tree/c9ecc2da61afde85dbe539025e3d931c6152ad75) | Selected pixel icons adapted for game menus and the default touch layout. The SVG groups identify their upstream icons with `data-pixelarticons`. The MIT notice ships in `assets/licenses/pixelarticons-license.txt`. |
| 16x16 RPG items | [Jetrel on OpenGameArt](https://opengameart.org/content/16x16-rpg-items) | Equipment placeholders and crafting categories in the default inventory. Selected tiles were cropped and converted to SVG paths. [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). |
| LiquidGlass | [shayann07/liquidglass](https://github.com/shayann07/liquidglass), [LICENSE](android/app/src/main/assets/licenses/liquidglass/LICENSE) and [NOTICE](android/app/src/main/assets/licenses/liquidglass/NOTICE) | Optical model and interaction references for the Android launcher and website. Apache-2.0. |
| RAL control layouts | [RAL-ControlPacks](https://github.com/RotatingArtDev/RAL-ControlPacks/tree/6d3979f1bb426867c7d669c73bb307625426b5ee), Calamity layout by 阳光下 | Starter control preset. MIT license included in `assets/licenses/ral-control-packs.txt`. |
| LZ4 1.10.0 | [LZ4](https://github.com/lz4/lz4) | UnityFS block decompression in the optional Android converter; BSD-2-Clause |
| vgmstream, libogg, libvorbis | [vgmstream](https://github.com/vgmstream/vgmstream), [Xiph.Org](https://www.xiph.org/) | FSB5 Vorbis decoding in the optional Android converter |
| tModLoader | [tModLoader/tModLoader](https://github.com/tModLoader/tModLoader), Copyright 2019 tModLoader Team | Runtime-patched user-imported game loader (MIT license ships in `assets/licenses/tmodloader-license.txt`) |

The mobile inventory deposit, loot and restock buttons use Terraria mobile UI artwork from the supplied game screenshots. Game artwork belongs to Re-Logic and its respective rights holders.

Android MonoMod binaries were already present in this checkout's previous launcher output and were preserved during restructuring. Their original source is RotatingArtLauncher's MonoMod archive (`sha256:690aa28beee8a877d40af5d344f13e8c5d3b1e3fe1737027418058db68018c7c`). The launcher prioritizes these Android detour libraries over desktop versions shipped in an imported game. Record any future replacement source and digest here.

The APK includes the unmodified [tModLoader 2026.09.3.1 release ZIP](https://github.com/tModLoader/tModLoader/releases/tag/v2026.09.3.1), including its managed FNA dependencies. Vanilla Terraria resources are supplied separately.

tML-specific patches from the user-supplied `D:\RotatingartLauncher\patches` are adapted in the external [tML-Pocket-Patches](https://github.com/FireworkSky/tML-Pocket-Patches) project: touch input, fullscreen presentation, render scale, frame pacing, FPS measurement, console compatibility and integrated hosting. The upstream GPL-3.0 text is retained in that repository and distributed in the APK as `launcher/RotatingartLauncher-LICENSE.txt`. See its README for versions, changes and exclusions. Frame pacing and device tuning are maintained in the patch repository under Game/.

The shared controls, localization and texture metadata live in `managed/MobileLauncher.Gameplay`. Mod-specific gameplay adapters live in `external/tML-Pocket-Patches/Mods`. The Android converter generates UI textures from the installed Terraria APK. The launcher editors follow the editing workflow and control schema in RotatingartLauncher.

The layout editor backdrop uses the Terraria screenshot from `UIGenerator/Content/Background/Idle.png` in [UIGenerator](https://github.com/NotLe0n/UIGenerator) by NotLe0n. The upstream project's MIT notice ships as `assets/licenses/uigenerator-license.txt`. Terraria imagery belongs to its respective rights holders.
