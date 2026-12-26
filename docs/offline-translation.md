# Offline translation: package contract and local checks

## Package contract

Use one ZIP per direction. The launcher accepts one package structure for `zh-Hans`, `es`, `pt` and `ru`. The existing integer `formatVersion: 3` is a schema marker only. There is no conversion, release ordering, filename convention for the picker, or automatic import of old resource directories. Installation reads the declared language and replaces that language's resources only after confirmation. Database upgrades and standalone correction exchange are independent of package installation.

The launcher supplies the common Bergamot workers and WASM. Do not include them in the archive. Model paths, component digests, vocabulary order and language pairs must match `TranslationTrust`. Only Chinese uses the reviewed script; the other three languages use standard rules. Dictionaries, profiles, rules and correction snapshots may grow. Update their counts, declarations and payload digests together. Whole ZIP digests, current vocabulary entry counts and the number of groups are not pinned. Changing a model or executable policy requires an explicit launcher trust review. See [redistribution review](offline-translation-licenses.md) before sharing.

Below is an **illustrative** shared-vocabulary manifest, not a ready-to-install package. Put `manifest.json` at the ZIP root. Replace the empty `sha256` object with the lowercase SHA-256 of every uncompressed payload, keyed by exact relative path, including the license and any zero-byte correction snapshot. Do not hash the manifest itself.

```json
{
  "type": "tml-offline-translation",
  "formatVersion": 3,
  "name": "English to Spanish",
  "sourceLanguage": "en",
  "targetLanguage": "es",
  "runtime": "bergamot-v1",
  "model": {
    "weights": "models/Mozilla-v2.1/model.enes.intgemm.alphas.bin",
    "shortlist": "models/Mozilla-v2.1/lex.50.50.enes.s2t.bin",
    "vocabs": ["models/Mozilla-v2.1/vocab.enes.spm"],
    "records": "models/Mozilla-v2.1/records.json"
  },
  "policy": {"kind": "standard"},
  "dictionaries": [],
  "termCount": 0,
  "corrections": "corrections/translations.jsonl",
  "sha256": {}
}
```

- Include the matching model records and `licenses/MPL-2.0`, plus notices and attribution for all redistributed material. File and digest checks are not a review of redistribution rights.
- An optional `dictionaries/terms.tsv` contains two UTF-8 columns for exact matches. Set `termCount` to its row count. Additional declared TSVs can also contain `scope`, `owner`, `priority`, `kind`, `source`, `target` separated by tabs. Use `workshop` with a decimal ID, `mod` with an internal name or `global` with `-`. Scope takes precedence over numeric priority. Use `exact`, `protect`, `template` or `replace`. Protected source and target must be identical; templates need one `{0}` in both strings and fixed text on both sides of the source slot.
- Standard packs omit all grouping fields and executable resources. The approved grouped Chinese policy uses API 1, `engine/offline.js`, two ordered vocabularies and declared profiles/shards. Preserve the reviewed script bytes, dictionary paths, owners, bucket mappings, counts and licenses when exporting. A digest supplied in a ZIP cannot authorize a new script.
- Chinese `profiles.tsv` maps `mod:` and `id:` keys to owners and `bucket:` owners to two lowercase hexadecimal digits (`00` through `ff`). List each populated `dictionaries/scope-xx.tsv` once in `shards`. Keep `scopeCount` equal to the number of owners and `scopeTerms` equal to the sum of data rows across shards. Multiple owners may share a bucket. Only declared, indexed data files are readable by the script.
- Maximum archive and extracted payload sizes are 192 MiB each, with at most 288 entries including directories (256 buckets plus 32 other entries). Each TSV or license is at most 4 MiB. The general glossary supports 65,536 rows; Chinese mapped tables, the index and individual shards support 8,192 rows per file. Standard rules are limited to 65,536 rows in total. Only the correction snapshot can be empty. JSONL is UTF-8 without BOM, up to 16 MiB, 100,000 lines, 4 MiB per line. A full description's source and target are each limited to 256 KiB of UTF-8 after newline normalization.

A complete package requires explicit `language`, `scene`, `mode`, `source` and `target` strings on each row. Use a decimal string `workshopId` for `title/full`, `overview/full` and `overview/segment`; omit it for `global/segment`. Example:

```jsonl
{"language":"es","scene":"title","mode":"full","workshopId":"42","source":"Tools","target":"Herramientas"}
```

The last valid row for a key wins after confirmation. Missing rows never delete local edits. Exports include original text and human translations. Sharing only corrections does not distribute a script or model.

### Corrections and recovery

- A Workshop ID is a decimal string from `1` through `18446744073709551615`, without signs or leading zeros. Both readers reject duplicate fields, non-string values, unknown fields and trailing data. The optional `origin` string never determines priority. Only standalone corrections can skip invalid rows after explicit confirmation. Standalone legacy pairs default to global only when `scene`, `mode` and `workshopId` are all absent. Language-less legacy corrections require confirmation.
- Standalone imports with no valid rows are rejected before a review or commit. A valid but unchanged input can still be reviewed. A complete ZIP may contain a zero-byte correction snapshot. Manifests, model records and all dictionary tables require valid UTF-8, even when their byte digests match.
- On startup, the launcher verifies the pending private export. A single intact snapshot remains available for retry. Damaged entries and ambiguous sets are moved aside in private storage, not delivered or deleted. Exporting again creates a new snapshot. A Workshop item's description passages apply only to descriptions, not to same-text tags, side labels, comments or changes.
- The 16 MiB and 100,000-row limits apply to the **merged snapshot per language**. The size includes JSON escaping, UTF-8 encoding and the LF after each row. Import previews account for replacements and additions. The database checks the final totals inside each save, import or package activation transaction. A failed check leaves the preceding revision, package and corrections intact.
- Database version 6 measures existing corrections without truncating them. Invalid historical records (for example IDs outside the unsigned 64-bit range) are retained privately in `correction_quarantine`, not applied as global translations. If a valid historical snapshot exceeds the limit, use **Export corrections** before removing any records. The launcher offers a recovery ZIP of individually verified JSONL parts, not an installable translation package. Unzip it and import selected parts within the per-language limit. A complete package export requires reducing the active set to fit first.

## Repeatable host gate

From the project root, point the fixture directory at approved `zh-Hans.zip`, `es.zip`, `ru.zip` and `pt.zip` files. These large files are local inputs, not test sources. The runtime gate resolves the sample Workshop and CalamityMod buckets from the current index. Keep the sample keys available when testing extensions to the reference packages. Use a recent Node.js with `fetch`, `Blob`, `Response` and worker threads (tested with Node 24). Force a fresh test execution when fixture paths or contents change.

```sh
export TML_TRANSLATION_FIXTURES="$PWD/translation-packages"
export TML_TEST_INFERENCE=1
./android/gradlew -p android :app:processDebugResources --rerun \
  :app:compileDebugAndroidTestKotlin --rerun :app:testDebugUnitTest --rerun
cargo fmt --manifest-path android/native/perf-rs/Cargo.toml --all -- --check
cargo test --manifest-path android/native/perf-rs/Cargo.toml --workspace
python3 scripts/build/launcher_strings.py
python3 scripts/checks/check_source_language.py
python3 -m unittest discover -s scripts/checks -p 'test_*.py'
```

On ARM64 Linux, `android/local.properties` may specify `android.aapt2FromMavenOverride` pointing to an executable host-compatible AAPT2. The Unix wrapper forwards this as a Gradle project option. An explicit `-Pandroid.aapt2FromMavenOverride=...` takes precedence.

`RealTranslationPackTest` validates each archive, exports a new snapshot and reimports into an independent private root. With inference enabled, `scripts/checks/translation-runtime.cjs` runs the APK loader with the bundled Node worker transport and compares model outputs, policy loads, resource requests, invocation counts and script bytes across roots. Check for four `identical after reimport` results. A skipped fixture test is not evidence of a successful round trip. The Node test is not an Android WebView, storage-provider or lifecycle test. Compiling instrumentation tests does not run them.

## Optional Android gate

Build and install the matching debug app and instrumentation APKs on a dedicated test device. Neither APK contains a model or third-party policy. Supply a copy of the approved Chinese ZIP to the debug app's private test directory. From the project root, using a POSIX host shell:

```sh
adb shell run-as app.com.tmlpocket mkdir -p files/translation-test
adb shell -T run-as app.com.tmlpocket dd of=files/translation-test/zh-Hans.zip bs=65536 < translation-packages/zh-Hans.zip
adb shell am instrument -w -e chinesePackage true \
  -e package app.com.tmlpocket.feature.launcher \
  app.com.tmlpocket.test/androidx.test.runner.AndroidJUnitRunner
```

The WebView success case is opt-in. Without the argument the case is skipped, not passed. With the argument, a missing, invalid or untrusted package fails the test. It checks two real scoped dictionary entries, topic-dependent translations, placeholder preservation and forced inference. The database test caps only a disposable SQLite database's page count to provoke a full-disk rollback; it does not fill the device. The JVM suite separately injects sync failures before publishing an import and an export. Do not substitute a passing host run for an Android run.
