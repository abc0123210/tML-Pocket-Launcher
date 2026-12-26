'use strict';

// Optional host gate for validated v3 fixtures. The loader is the APK's own script;
// the browser Worker transport is replaced by the bundled worker's Node transport.
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { Worker } = require('node:worker_threads');
const assets = path.resolve(__dirname, '../../android/app/src/main/assets');
const loader = fs.readFileSync(path.join(assets, 'mod-translation.html'), 'utf8').split('<script>')[1].split('</script>')[0];
const policyPath = 'engine/offline.js';
const sample = 'This mod adds new tools for building houses.';

function page(bindings) {
    const window = {};
    vm.runInNewContext(loader, { window, ...bindings });
    return window;
}

async function checkCallbacks() {
    let complete;
    let latePreview;
    const window = page({
        document: { createElement: () => ({}), head: { appendChild: script => script.onload() } },
        loadOfflinePipeline: () => ([input], scope, infer, preview) => {
            if (input === 'blocked') return new Promise(resolve => { complete = resolve; latePreview = preview; });
            if (input === 'invalid') return [];
            return [input];
        },
    });
    const spec = { language: 'zh-Hans', policy: 'pinned-js', policyEntry: policyPath };
    window.configure(spec);
    const old = window.submitBatch(1, ['blocked'], {}, false);
    await new Promise(setImmediate);
    window.shutdown();
    await window.submitBatch(2, ['new'], {}, false);
    latePreview(['old']);
    complete(['old']);
    await old;
    assert.equal(window.takeBatch(1), null);
    assert.equal(window.takeBatch(2).values[0], 'new');
    await window.submitBatch(3, ['invalid'], {}, false);
    assert.equal(window.takeBatch(3).error, 'invalid-result');
    const broken = page({ document: { createElement: () => ({}), head: { appendChild: script => script.onerror() } } });
    broken.configure(spec);
    await broken.submitBatch(1, ['probe'], {}, false);
    assert.equal(broken.takeBatch(1).error, 'policy-load');

    // A failed retry must not undo other rows, and a title must never trigger prose retries.
    let calls = 0;
    const retry = page({
        document: { createElement: () => ({}), head: { appendChild: script => script.onload() } },
        loadOfflinePipeline: () => texts => {
            calls++;
            if (texts.length === 1) throw Error('Retry failed');
            return ['First translation', texts[1]];
        },
    });
    retry.configure(spec);
    const inputs = ['First', 'This line contains several English words.'];
    for (const scene of ['title', 'overview']) {
        await retry.submitBatch(1, inputs, {scene}, false);
        assert.deepEqual(Array.from(retry.takeBatch(1).values), ['First translation', inputs[1]]);
        assert.equal(calls, scene === 'title' ? 1 : 3);
    }
}

async function run(directory) {
    const read = name => fs.readFileSync(path.join(directory, name));
    const manifest = JSON.parse(read('manifest.json'));
    assert.equal(manifest.formatVersion, 3);
    const language = manifest.targetLanguage;
    const pinned = language === 'zh-Hans';
    assert.equal(manifest.policy.kind, pinned ? 'pinned-js' : 'standard');
    const report = { language, loads: 0, calls: 0, paths: [], outputs: [] };
    const allowed = new Set([...manifest.dictionaries, manifest.profiles, ...(manifest.shards || []),
        manifest.model.weights, manifest.model.shortlist, ...manifest.model.vocabs]);
    const engine = path.join(assets, 'translation/engine');
    class ModelWorker {
        constructor() {
            this.worker = new Worker(path.join(engine, 'translator-worker.js'));
            this.worker.on('message', data => this.onmessage({ data }));
            this.worker.on('error', err => this.onerror(err));
        }
        postMessage(message, buffers) {
            if (message.name === 'translate') report.calls++;
            this.worker.postMessage(message, buffers);
        }
        terminate() { return this.worker.terminate(); }
    }
    const window = page({
        Blob, URL, Worker: ModelWorker,
        fetch: async url => {
            const name = url.slice(1);
            if (['engine/translator-worker.js', 'engine/bergamot-translator-worker.js', 'engine/bergamot-translator-worker.wasm'].includes(name)) {
                return new Response(fs.readFileSync(path.join(assets, 'translation', name)));
            }
            assert(allowed.has(name));
            report.paths.push(name);
            return new Response(read(name));
        },
        document: { createElement: () => ({}), head: { appendChild(script) {
            assert(pinned && script.src === '/' + policyPath);
            report.loads++;
            script.onload();
        } } },
        loadOfflinePipeline: async localFile => {
            const code = read(policyPath);
            report.hash = createHash('sha256').update(code).digest('hex');
            // This regression fixture is the reviewed grouped policy, never arbitrary ZIP code.
            assert.equal(report.hash, '5ab6d506c9dff1107d4a2d42d27b5ef3b9803cc91f815757a2b859f4ae5b7a4a');
            const load = vm.runInNewContext(code.toString() + '\nloadOfflinePipeline', {});
            return load(localFile);
        },
    });
    window.configure({ language, model: manifest.model, policy: manifest.policy.kind, policyEntry: manifest.policy.entry });
    let id = 0;
    async function translate(texts, scope, direct = false) {
        await window.submitBatch(++id, texts, { scene: 'overview', modId: '', workshopId: '', topic: '', ...scope }, direct);
        const result = window.takeBatch(id);
        assert(!result.error, `${language}: ${result.error}`);
        const values = Array.from(result.values);
        report.outputs.push(values);
        return values;
    }
    try {
        const [output] = await translate([sample], {}, true);
        assert(output && output !== sample);
        if (pinned) {
            const workshop = await translate(['Which Mod Is This From?', 'Internal name'], { workshopId: '2563851005' });
            const terms = await translate(['Rogue', 'Bar', 'This mod adds 12 new weapons.', sample], { modId: 'CalamityMod', topic: 'crafting:prose' });
            const bars = await translate(['Bar', '{0}', 'https://example.org'], { topic: 'bars:prose' });
            assert.notEqual(workshop[0], 'Which Mod Is This From?');
            assert.notEqual(terms[0], 'Rogue');
            assert.notEqual(terms[1], bars[0]);
            assert(terms[2].includes('12'));
            assert.deepEqual(bars.slice(1), ['{0}', 'https://example.org']);
            const index = new Map(read(manifest.profiles).toString().trimEnd().split(/\r?\n/).map(row => row.split('\t')));
            for (const key of ['id:2563851005', 'mod:calamitymod']) {
                const bucket = index.get(`bucket:${index.get(key)}`);
                assert(bucket && report.paths.includes(`dictionaries/scope-${bucket}.tsv`), `Missing scope for ${key}`);
            }
            assert(report.calls > 1, 'The regression corpus must exercise policy-driven inference');
            const descriptions = [
                'Both ultimates can hit bosses even while they are invulnerable or untargetable.',
                'Holding the Vampire Reaver puts you in Blood Frenzy, and it does not end until the Blood Moon is over.',
                'Created by Shashwambam as a comission for §EloFromKM0¦',
            ];
            const [attack, effect, credit] = await translate(descriptions, {topic: ':list'});
            for (const line of [attack, effect, credit]) assert(/\p{Script=Han}/u.test(line), line);
            assert(/boss/i.test(attack));
            assert(credit.includes('Shashwambam') && credit.includes('§EloFromKM0¦'), credit);
            assert(!credit.includes('90001') && !credit.includes('90002'));
        } else {
            assert.deepEqual(await translate([sample], {}), [output]);
        }
        assert.equal(report.loads, pinned ? 1 : 0);
        return report;
    } finally {
        window.shutdown();
    }
}

(async () => {
    await checkCallbacks();
    const roots = process.argv.slice(2);
    if (roots.length) {
        assert.equal(roots.length, 2);
        const before = await run(roots[0]);
        const after = await run(roots[1]);
        assert.deepEqual(after, before);
        console.log(`${before.language}: ${before.loads} policy loads, ${before.calls} inference calls; identical after reimport`);
    }
})().catch(error => { console.error(error); process.exitCode = 1; });
