#!/usr/bin/env python3
"""Cross-platform (Linux/macOS) equivalents of the Windows PowerShell Gradle preBuild scripts."""

from __future__ import annotations

import fcntl
import hashlib
import io
import json
import lzma
import os
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]

REQUIRED_SUBMODULES = [
    ("external/SDL", "a11d64ff44fdeb22af604d7bc1c77e941bfd0d67"),
    ("external/FNA3D", "39a1246b72ce566459e6c695750f68a59abdaf16"),
    ("external/FAudio", "c370ada0eedcab8d9c270b5c5fc2274f4e7f3ec6"),
]

REQUIRED_REFERENCES = [
    "FNA",
    "ReLogic",
    "TerrariaHooks",
    "Newtonsoft.Json",
    "log4net",
    "Hjson",
]


def find_executable(name: str, extra_dirs: list[Path]) -> str:
    found = shutil.which(name)
    if found:
        return found
    for directory in extra_dirs:
        candidate = directory / name
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    raise RuntimeError(f"Required executable '{name}' was not found in PATH or standard user paths.")


def run(cmd: list[str], cwd: Path | None = None, env: dict[str, str] | None = None) -> None:
    print("+", " ".join(cmd), flush=True)
    subprocess.run(cmd, cwd=cwd, env=env, check=True)


def verify_external_sources() -> None:
    git = find_executable("git", [])
    git_dir = Path(
        subprocess.check_output(
            [git, "-C", str(REPO_ROOT), "rev-parse", "--absolute-git-dir"],
            text=True,
        ).strip()
    )
    for rel_path, expected in REQUIRED_SUBMODULES:
        sub_path = REPO_ROOT / rel_path
        if not sub_path.is_dir() or not (sub_path / ".git").exists():
            raise RuntimeError(
                f"Submodule '{rel_path}' is not initialized. "
                "Run 'git submodule update --init --recursive external/SDL external/FNA3D external/FAudio'."
            )
        mod_dir = git_dir / "modules" / rel_path
        if mod_dir.is_dir():
            head = subprocess.check_output(
                [git, "--git-dir", str(mod_dir), "--work-tree", str(sub_path), "rev-parse", "HEAD"],
                text=True,
            ).strip()
        else:
            head = subprocess.check_output(
                [git, "-C", str(sub_path), "rev-parse", "HEAD"],
                text=True,
            ).strip()
        if head != expected:
            raise RuntimeError(f"Submodule '{rel_path}' is at '{head}', expected '{expected}'.")
        print(f"Verified {rel_path} at {head}")


def prepare_game_references() -> None:
    references = REPO_ROOT / "build/game-references"
    config_file = references / "source.txt"
    tml_root_str = os.environ.get("TML_REFERENCE_ROOT", "").strip()
    if not tml_root_str and config_file.is_file():
        tml_root_str = config_file.read_text(encoding="utf-8").strip()
    if not tml_root_str or not (Path(tml_root_str) / "tMLMod.targets").is_file():
        cached_ok = (references / "tModLoader.dll").is_file() and all(
            (references / f"{name}.dll").is_file() for name in REQUIRED_REFERENCES
        )
        if cached_ok:
            print(f"Using cached compile-only references in {references} (not packaged in the APK).")
            return
        raise RuntimeError(
            "Set TML_REFERENCE_ROOT to an installed, precompiled tModLoader release "
            "(containing tMLMod.targets and tModLoader.dll)."
        )
    tml_root = Path(tml_root_str).resolve()
    references.mkdir(parents=True, exist_ok=True)
    shutil.copy2(tml_root / "tModLoader.dll", references / "tModLoader.dll")

    libraries = tml_root / "Libraries"
    for name in REQUIRED_REFERENCES:
        matches = [
            p
            for p in libraries.rglob(f"{name}.dll")
            if p.is_file()
            and not any(
                part.startswith("runtime") or part == "BuildHost-netcore"
                for part in p.relative_to(libraries).parts
            )
        ]
        if len(matches) != 1:
            raise RuntimeError(f"Expected one precompiled reference for {name}; found {len(matches)}")
        shutil.copy2(matches[0], references / f"{name}.dll")

    config_file.write_text(str(tml_root), encoding="utf-8")
    print(f"Prepared local compile-only references from {tml_root} (not packaged in the APK).")


def prepare_launcher_assets(arm32: bool = False) -> None:
    lock_path = REPO_ROOT / "build/launcher-assets.lock"
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    with lock_path.open("w", encoding="utf-8") as lock_file:
        fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX)
        _prepare_launcher_assets_locked(arm32)


def _prepare_launcher_assets_locked(arm32: bool = False) -> None:
    home = Path.home()
    dotnet = find_executable("dotnet", [home / ".dotnet", Path("/usr/share/dotnet")])
    env = os.environ.copy()
    env["DOTNET_ROOT"] = str(Path(dotnet).parent)
    env["PATH"] = f"{Path(dotnet).parent}{os.pathsep}{env.get('PATH', '')}"

    host_project = REPO_ROOT / "managed/MobileLauncher.Host/MobileLauncher.Host.csproj"
    stores_project = REPO_ROOT / "managed/MobileLauncher.Stores/MobileLauncher.Stores.csproj"
    gameplay_project = REPO_ROOT / "managed/MobileLauncher.Gameplay/MobileLauncher.Gameplay.csproj"
    patches_project = REPO_ROOT / "external/tML-Pocket-Patches/MobileLauncher.Patches.csproj"
    patcher_project = REPO_ROOT / "scripts/build/monomod-jit-patcher/MonoModJitPatcher.csproj"
    steamkit_trimmer_project = REPO_ROOT / "scripts/build/steamkit-trimmer/SteamKitTrimmer.csproj"

    publish_root = REPO_ROOT / "build/launcher-publish"
    asset_parent = (REPO_ROOT / "android/app/src/main/assets").resolve()
    asset_root = asset_parent / "launcher"

    for generated in (publish_root, asset_root, asset_parent / "game"):
        resolved = generated.resolve()
        if not str(resolved).startswith(str(REPO_ROOT.resolve()) + os.sep):
            raise RuntimeError(f"Refusing to clean path outside checkout: {resolved}")
        if resolved.exists():
            shutil.rmtree(resolved)

    run(
        [
            dotnet,
            "publish",
            str(host_project),
            "-c",
            "Release",
            "-p:UseAppHost=false",
            "-p:DebugType=None",
            "-p:DebugSymbols=false",
            "--self-contained",
            "false",
            "-o",
            str(publish_root),
        ],
        cwd=REPO_ROOT,
        env=env,
    )
    run(
        [
            dotnet,
            "publish",
            str(stores_project),
            "-c",
            "Release",
            "-p:UseAppHost=false",
            "-p:DebugType=None",
            "-p:DebugSymbols=false",
            "--self-contained",
            "false",
            "-o",
            str(publish_root / "Stores"),
        ],
        cwd=REPO_ROOT,
        env=env,
    )

    shutil.copytree(publish_root, asset_root)

    # Remove unused x86-only / legacy Mono / Windows-DIA MonoMod assemblies.
    unused_monomod_dlls = {
        "MonoMod.Iced.dll",
        "Mono.Cecil.Mdb.dll",
        "Mono.Cecil.Pdb.dll",
    }
    compat_dir = asset_root / ("MonoMod.Android" if arm32 else "MonoMod.Android11")
    compat_dir.mkdir(parents=True, exist_ok=True)
    monomod_arm32_dir = REPO_ROOT / "external/monomod-arm32"
    for dll in monomod_arm32_dir.glob("*.dll"):
        if dll.name in unused_monomod_dlls or dll.name == "System.IO.Hashing.dll":
            continue
        shutil.copy2(dll, compat_dir / dll.name)
    shutil.copy2(monomod_arm32_dir / "LICENSE", compat_dir / "LICENSE")
    for unused_name in unused_monomod_dlls:
        candidate = asset_root / "MonoMod.Android" / unused_name
        if candidate.is_file():
            candidate.unlink()

    # Trim unreachable GC/WebUI/Internal protobuf DTOs from SteamKit2.dll.
    stores_dir = asset_root / "Stores"
    steamkit_dll = stores_dir / "SteamKit2.dll"
    stores_dll = stores_dir / "MobileLauncher.Stores.dll"
    if steamkit_dll.is_file() and stores_dll.is_file():
        trimmed_tmp = stores_dir / "SteamKit2.trimmed.dll"
        run(
            [
                dotnet,
                "run",
                "--project",
                str(steamkit_trimmer_project),
                "-c",
                "Release",
                "--",
                str(stores_dll),
                str(steamkit_dll),
                str(trimmed_tmp),
            ],
            cwd=REPO_ROOT,
            env=env,
        )
        trimmed_tmp.replace(steamkit_dll)

    if not arm32:
        run(
            [
                dotnet,
                "run",
                "--project",
                str(patcher_project),
                "-c",
                "Release",
                "--",
                "--dotnet11",
                str(monomod_arm32_dir / "MonoMod.Core.dll"),
                str(compat_dir / "MonoMod.Core.dll"),
            ],
            cwd=REPO_ROOT,
            env=env,
        )

        run(
            [
                dotnet,
                "run",
                "--project",
                str(patcher_project),
                "-c",
                "Release",
                "--",
                str(REPO_ROOT / "external/monomod/MonoMod.Core.dll"),
                str(asset_root / "MonoMod.Android/MonoMod.Core.dll"),
            ],
            cwd=REPO_ROOT,
            env=env,
        )

    run(
        [
            sys.executable,
            str(REPO_ROOT / "scripts/build/draw-control-art.py"),
            str(asset_root / "touch-drawings.json"),
        ],
        cwd=REPO_ROOT,
        env=env,
    )

    prepare_game_references()
    saves = REPO_ROOT / "managed/MobileLauncher.Saves"
    run([dotnet, "build", str(saves / "MobileLauncher.Saves.csproj"), "-c", "Release", "--nologo"],
        cwd=REPO_ROOT, env=env)
    shutil.copy2(saves / "bin/Release/net10.0/MobileLauncher.Saves.dll", asset_root / "Stores")

    run(
        [
            dotnet,
            "build",
            str(gameplay_project),
            "-c",
            "Release",
            "-p:DebugType=None",
            "-p:DebugSymbols=false",
            "--nologo",
        ],
        cwd=REPO_ROOT,
        env=env,
    )
    shutil.copy2(
        REPO_ROOT / "managed/MobileLauncher.Gameplay/bin/Release/net10.0/MobileLauncher.Gameplay.dll",
        asset_root / "MobileLauncher.Gameplay.dll",
    )

    run(
        [
            dotnet,
            "build",
            str(patches_project),
            "-c",
            "Release",
            "-p:DebugType=None",
            "-p:DebugSymbols=false",
            "--nologo",
            f"-p:LauncherRoot={REPO_ROOT}",
            f"-p:DirectoryBuildPropsPath={REPO_ROOT / 'managed/Directory.Build.props'}",
        ],
        cwd=REPO_ROOT,
        env=env,
    )
    shutil.copy2(
        REPO_ROOT / "external/tML-Pocket-Patches/bin/Release/net10.0/MobileLauncher.Patches.dll",
        asset_root / "MobileLauncher.Patches.dll",
    )
    shutil.copy2(REPO_ROOT / "external/tML-Pocket-Patches/bin/Release/net10.0/Pocket.Patches.Abstractions.dll", asset_root)
    shutil.copy2(
        REPO_ROOT / "external/tML-Pocket-Patches/LICENSE",
        asset_root / "RotatingartLauncher-LICENSE.txt",
    )

    for pattern in ("*.pdb", "*.xml"):
        for extra in asset_root.rglob(pattern):
            extra.unlink()

    # Keep drawing recipes loose for TouchDrawings.kt (never read from extracted filesDir/launcher).
    loose_assets = {"touch-drawings.json", "calamity-drawings.json"}
    payload_files: list[tuple[str, Path]] = []
    hashes: dict[str, str] = {}
    for file_path in sorted(p for p in asset_root.rglob("*") if p.is_file()):
        rel = file_path.relative_to(asset_root).as_posix()
        if rel in loose_assets:
            continue
        hashes[rel] = hashlib.sha256(file_path.read_bytes()).hexdigest().lower()
        payload_files.append((rel, file_path))

    for required in (
        "MobileLauncher.Host.dll",
        "MobileLauncher.Host.deps.json",
        "MobileLauncher.Host.runtimeconfig.json",
        "MobileLauncher.Bootstrap.dll",
        "MobileLauncher.Patches.dll",
        "MobileLauncher.Gameplay.dll",
    ):
        if required not in hashes:
            raise RuntimeError(f"Launcher publish is missing {required}")

    # Sort payload files by basename/extension so identical Mono.Cecil / MonoMod files sit adjacent in LZMA2 window.
    payload_files.sort(key=lambda item: (Path(item[0]).suffix.lower(), Path(item[0]).name.lower(), item[0]))
    tar_buf = io.BytesIO()
    with tarfile.open(fileobj=tar_buf, mode="w", format=tarfile.USTAR_FORMAT) as tf:
        for rel, file_path in payload_files:
            data = file_path.read_bytes()
            ti = tarfile.TarInfo(rel)
            ti.size = len(data)
            ti.mtime = 0
            ti.uid = 0
            ti.gid = 0
            ti.uname = ""
            ti.gname = ""
            ti.mode = 0o644
            tf.addfile(ti, io.BytesIO(data))

    payload_xz = asset_root / "payload.tar.xz"
    xz_filters = [{"id": lzma.FILTER_LZMA2, "preset": 9 | lzma.PRESET_EXTREME, "dict_size": 8 * 1024 * 1024}]
    compressed = lzma.compress(tar_buf.getvalue(), format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, filters=xz_filters)
    payload_xz.write_bytes(compressed)

    # Remove loose payload files now stored inside payload.tar.xz.
    for _, file_path in payload_files:
        file_path.unlink()
    for directory in sorted((p for p in asset_root.rglob("*") if p.is_dir()), reverse=True):
        if not any(directory.iterdir()):
            directory.rmdir()

    runtime_version = "11.0.0" if arm32 else (REPO_ROOT / "android/runtime/runtime-version.txt").read_text().strip()
    supported_runtimes = ["11.0.0"] if arm32 else [runtime_version, "11.0.0"]
    manifest = {
        "formatVersion": 3,
        "assembly": "MobileLauncher.Host.dll",
        "runtime": runtime_version,
        "supportedRuntimes": supported_runtimes,
        "payload": "payload.tar.xz",
        "files": hashes,
    }
    (asset_root / "manifest.json").write_text(json.dumps(manifest, separators=(",", ":")), encoding="utf-8")
    print(f"Prepared launcher-only assets (payload.tar.xz: {len(compressed) / 1024:.1f} KiB for {len(payload_files)} files).")


def main() -> int:
    if len(sys.argv) < 2 or len(sys.argv) > 3:
        print("Usage: prepare-launcher-linux.py <verify-sources|prepare-launcher> [--arm32]", file=sys.stderr)
        return 2
    action = sys.argv[1]
    arm32 = len(sys.argv) == 3 and sys.argv[2] == "--arm32"
    if len(sys.argv) == 3 and not arm32:
        print(f"Unknown option: {sys.argv[2]}", file=sys.stderr)
        return 2
    if action == "verify-sources":
        verify_external_sources()
    elif action == "prepare-launcher":
        prepare_launcher_assets(arm32=arm32)
    else:
        print(f"Unknown action: {action}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
