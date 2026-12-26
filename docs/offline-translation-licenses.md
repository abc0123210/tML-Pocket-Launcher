# Offline Translation Redistribution License Review

This document reviews redistribution evidence for the current **four offline translation packages**. It covers the APK-supplied Bergamot engine, the Simplified Chinese policy script and dictionaries, and the four language packages (`zh-Hans`, `ru`, `es`, `pt`). It does not treat file hashes or successful package validation as proof of redistribution rights.

This is a repository evidence review, not legal advice. Where the available files do not establish a right to redistribute a component, the conclusion below is deliberately **not cleared for publication** rather than inferred from adjacent licenses.

## Reviewed artifacts

The following SHA-256 values identify the reviewed inputs, not an installation allowlist. New dictionary content, translations and rights notices must be reviewed on their own merits. Exports containing human corrections are not covered by the conclusions for empty snapshots.

| Target | ZIP SHA-256 |
| --- | --- |
| `es` | `30670b4cffc3cdd32e875f7569ae7656c5b228d7f374c8d522785eb1bad38008` |
| `pt` | `9719840eb80974e1e5007d1709418c81948121dfbf2d21bc0f1fbccb4e850491` |
| `ru` | `7b8484bc7f65261e0045592cb922757b4d144a43457f77ecb898a65a906301ba` |
| `zh-Hans` | `684444e0b452aa18dc615b536f22c6811417a023f93de21d78a4923ca6d57fb6` |

**Decision:** retain the packaged license and source notice for the engine, and the model license and provenance for Spanish, Portuguese and Russian. Do not publish the complete Chinese package until the rights to its custom script and dictionary corpus have been documented. This review concerns the translation components, not the entire launcher or third-party game content.

## APK engine

The launcher supplies the common translation runtime from:

- `android/app/src/main/assets/translation/engine/translator-worker.js`
- `android/app/src/main/assets/translation/engine/bergamot-translator-worker.js`
- `android/app/src/main/assets/translation/engine/bergamot-translator-worker.wasm`
- `android/app/src/main/assets/translation/MPL-2.0`

The generated glue identifies itself as `BERGAMOT_VERSION_FULL = "v0.4.5+4917c11"`. Upstream Bergamot commit `4917c11` is public here:

- https://github.com/mozilla/bergamot-translator/commit/4917c11

At that exact revision, `wasm/module/package.json` declares package version `0.4.5`, license `MPL-2.0`, lists `bergamot-translator-worker.js`, `bergamot-translator-worker.wasm`, and `translator-worker.js` among the packaged files, and records the Emscripten build command used to create the worker JS/WASM:

- https://raw.githubusercontent.com/mozilla/bergamot-translator/4917c11/wasm/module/package.json

The exact upstream license at the same revision is:

- https://raw.githubusercontent.com/mozilla/bergamot-translator/4917c11/LICENSE

MPL-2.0 section 2.1 grants rights to use, reproduce, make available, modify, distribute, and otherwise exploit covered contributions. For executable form, section 3.2 additionally requires that the covered software be made available in Source Code Form and that recipients of the executable be informed how they can obtain that source by reasonable means. Section 3.4 requires preservation of substantive license notices.

The APK ships the license and the source location in `assets/translation/MPL-2.0` and `assets/translation/NOTICE.txt`. `THIRD_PARTY_NOTICES.md` links the corresponding revision. Keep the worker sources and build instructions available when redistributing executable builds. If engine code changes, publish the matching source and update the notice. The version string identifies the upstream revision, not a reproducible-build attestation.

The correction reader uses Google Gson 2.11.0 ([Apache-2.0](https://github.com/google/gson/blob/gson-parent-2.11.0/LICENSE)). The notice points to the existing Apache License 2.0 text shipped with the APK.

## Mozilla model files

The four packages use Mozilla translation models:

- `zh-Hans`: Mozilla v2.2 English-to-Simplified-Chinese model, shortlist, source vocabulary, and target vocabulary.
- `ru`: Mozilla v2.1 English-to-Russian model, shortlist, and shared vocabulary.
- `es`: Mozilla v2.1 English-to-Spanish model, shortlist, and shared vocabulary.
- `pt`: Mozilla v2.1 English-to-Portuguese model, shortlist, and shared vocabulary.

The historical Firefox Translations model repository has a root MPL-2.0 license:

- https://github.com/mozilla/firefox-translations-models
- https://raw.githubusercontent.com/mozilla/firefox-translations-models/main/LICENSE

Its README states that models were deployed through Mozilla Remote Settings. The project-local pack tooling pins the Remote Settings collection and attachment CDN:

- Records: https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models/records
- Attachment CDN: https://firefox-settings-attachments.cdn.mozilla.net/

Mozilla's current translations repository gives an additional explicit statement that the trained model files are distributed under MPL 2.0:

- https://github.com/mozilla/translations
- https://raw.githubusercontent.com/mozilla/translations/main/README.md

Each ZIP contains `models/Mozilla-v2.*/records.json` with the Remote Settings attachment identities, hashes, sizes and model version, and `licenses/MPL-2.0`. Spanish, Portuguese and Russian additionally include `licenses/MODEL-SOURCES.json` with source links. The Chinese package records its two distinct vocabularies separately.

**Result:** the Mozilla model components in all four packages are cleared for redistribution under MPL-2.0 on the evidence currently available. Preserve the MPL text and the model source/provenance records. Do not describe the model license as licensing unrelated custom scripts or dictionary content.

## Simplified Chinese policy script

The Chinese package declares:

```text
policy.kind = pinned-js
policy.api = 1
policy.entry = engine/offline.js
```

The packaged `engine/offline.js` has SHA-256 `5ab6d506c9dff1107d4a2d42d27b5ef3b9803cc91f815757a2b859f4ae5b7a4a`. This establishes identity, not copyright permission.

No license header or copyright statement was found in `engine/offline.js`, and no separate license/source record for that script was found in the reviewed package metadata or existing project notices. The bundled Mozilla MPL-2.0 file is evidence for Mozilla/Bergamot material; there is no evidence that Mozilla authored or licensed this custom policy script.

**Result:** `engine/offline.js` is **not currently cleared for public redistribution** from the repository evidence alone. Before publishing `zh-Hans.zip`, record an explicit grant from the copyright holder. A practical fix is to place the script under a stated project-compatible license and preserve that notice in the package, but that license choice must be made by whoever actually owns the script; it cannot be manufactured from surrounding files.

## Simplified Chinese dictionaries and existing MIT notices

The Chinese package includes the large dictionary set declared by its manifest: `terms.tsv`, `mod-translation-zh.tsv`, `workshop-translation-zh.tsv`, `profiles.tsv`, and all declared `scope-*.tsv` shards.

Three upstream MIT license texts are already preserved:

- Fargo Team / Fargo's Souls: `licenses/Fargowilta-FargowiltasSouls.txt`
- ImproveGame: `licenses/ImproveGame.txt`
- Magic Storage: `licenses/blushiemagic-MagicStorage.txt`

The local copies contain the standard MIT permission to use, copy, modify, publish, distribute, sublicense, and sell copies, conditioned on retaining the copyright and permission notice.

Public upstream evidence matches the repository identities and, for Fargo's Souls and Magic Storage, shows a repository-level MIT license:

- Fargo Team / FargosSoulsMod: https://github.com/Fargo-Team/FargosSoulsMod
- ImproveGame: https://github.com/487666123/ImproveGame
- Magic Storage: https://github.com/blushiemagic/MagicStorage

ImproveGame needs extra caution: its current README explicitly says that `.cs` source code, `.md` documentation, and build configuration are under MIT, while images, audio, video, animation, shaders, and art source files are outside that MIT grant and remain with their creators. That statement does not affirmatively establish that every localization or dictionary string copied into this corpus is MIT-licensed. Therefore the bundled ImproveGame MIT text must not be treated as a blanket license for all ImproveGame-derived dictionary rows without tracing those rows to covered upstream material.

These notices are useful and should remain in `zh-Hans.zip`, but they do **not** establish a license for the entire dictionary corpus. The dictionaries contain rows associated with many scopes and source texts beyond those three projects. No complete inventory was found mapping every redistributed source string and every Chinese translation to a copyright holder and license. There is also no repository-level grant covering the Chinese translations as a collected corpus.

This distinction matters because an MIT license from one mod cannot authorize copying text owned by an unrelated mod or game, and a license on source software does not automatically establish ownership of independently produced translations unless the relevant license/ownership chain covers them.

**Result:** the three existing MIT notices are sufficient only for the covered upstream material and should be retained, but the **Chinese dictionary corpus as a whole is not cleared for public redistribution** on current evidence. Publication should wait for either:

1. a corpus-wide license from the party or parties who own the compiled translations and confirmation that included source strings may be redistributed; or
2. a row/source inventory proving that every redistributed copyrighted source segment and translation is under a compatible redistribution license.

Rows for which no such evidence exists must not be assumed licensed.

## Four-package publication decision

### Russian, Spanish, and Portuguese

The verified `ru`, `es`, and `pt` packages use `policy.kind = standard`, have no dictionaries, and contain no JS/WASM engine payload. Their relevant payload is Mozilla model data plus `records.json`, `MODEL-SOURCES.json`, MPL-2.0, and an empty correction file.

**Decision: YES — publishable**, with the existing MPL-2.0 and model provenance preserved.

### Simplified Chinese

The verified `zh-Hans` package contains two legally distinct groups:

- Mozilla model files: **cleared under MPL-2.0**.
- Custom `engine/offline.js` and the compiled Chinese dictionary corpus: **redistribution evidence incomplete**.

The three bundled MIT notices resolve only their specific covered upstream projects, not the rest of the corpus or the custom policy script.

**Decision: NO — not ready for public redistribution as-is.** The package becomes publishable only after the custom script and dictionary rights are affirmatively documented or the uncleared material is removed/replaced.

## Evidence boundaries

The review intentionally does not claim any of the following without evidence:

- that MPL-2.0 on the Mozilla models licenses `engine/offline.js`;
- that the three bundled MIT notices license every Chinese dictionary row;
- that package hashes prove redistribution permission;
- that publicly accessible model attachments alone imply a redistribution license without the separate MPL evidence;
- that a successful runtime/package check constitutes a license review.

The repository's own `docs/offline-translation.md` makes the same useful distinction: model records, license files, notices, and attribution must accompany redistributed material, and file/digest checks are not a review of redistribution rights.
