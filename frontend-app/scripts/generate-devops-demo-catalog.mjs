#!/usr/bin/env node
/**
 * Generates src/demo/devOpsScriptCatalog.json: the DevOps-in-the-Box catalogue the live site
 * serves from /api/dev_ops_script, rebuilt from the backend's own seed sources so the demo shows
 * the same scripts, with the same code, instead of a hand-written stand-in.
 *
 * The live catalogue is whatever xamops-service has seeded into devops_script. Two seeders write
 * it, and this script replays both in the order they ran on the long-lived databases:
 *
 *   1. DataInitializer.loadDevOpsScripts: 57 untagged legacy scripts, loaded when the table was
 *      empty (October 2025). On production these are still the first rows.
 *   2. DevOpsScriptSeedLoader (June 2026): terraform_scripts_seed.sql (32 scripts, with tag and
 *      provider rows), then the bash, python and ansible manifests and their code files. Manifest
 *      entries are skipped when a script of the same name already exists, exactly as
 *      DevOpsScriptSeedLoader.loadFullManifest does. Two ansible playbooks share their names with
 *      bash scripts, so the live site has 160 scripts, not 162.
 *
 * The JSON holds the seed data as stored, including its gaps: the legacy rows carry no tags or
 * providers, and manifest scripts have no usage text, download count or date. Filling those in
 * for display is the demo module's job (src/demo/devOpsScriptsDemo.ts), not this one's.
 *
 * Regenerate after changing any seed source:
 *   node scripts/generate-devops-demo-catalog.mjs
 *
 * It reads ../xamops-service, which is outside the frontend Docker build context, so it is a
 * manual step and its output is committed. The build never runs it.
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const SERVICE = join(root, '..', 'xamops-service', 'src', 'main');
const SEED_DIR = join(SERVICE, 'resources', 'data', 'seed');
const DATA_INITIALIZER = join(SERVICE, 'java', 'com', 'xammer', 'cloud', 'config', 'DataInitializer.java');
const OUT = join(root, 'src', 'demo', 'devOpsScriptCatalog.json');

/** The order DevOpsScriptSeedLoader.FULL_MANIFESTS loads them in. */
const FULL_MANIFESTS = ['bash', 'python', 'ansible'];

const read = (path) => readFileSync(path, 'utf8').replace(/\r\n/g, '\n');

function fail(message) {
  console.error(`generate-devops-demo-catalog: ${message}`);
  process.exit(1);
}

// ─── 1. Legacy scripts (DataInitializer.java) ────────────────────────────────

/** Java string-literal escapes, as the compiler interprets them. */
function unescapeJava(raw) {
  const simple = { n: '\n', t: '\t', r: '\r', b: '\b', f: '\f', s: ' ', '"': '"', "'": "'", '\\': '\\' };
  return raw.replace(/\\(u+[0-9a-fA-F]{4}|[0-7]{1,3}|\n|.)/g, (match, esc) => {
    if (esc === '\n') return ''; // line continuation inside a text block
    if (esc in simple) return simple[esc];
    if (esc[0] === 'u') return String.fromCharCode(parseInt(esc.replace(/^u+/, ''), 16));
    if (/^[0-7]+$/.test(esc)) return String.fromCharCode(parseInt(esc, 8));
    fail(`unknown Java escape ${match}`);
  });
}

/**
 * A text block's value (JLS 15.8.2): strip the indentation common to its non-blank lines and the
 * closing-delimiter line, strip trailing spaces, then interpret escapes.
 */
function javaTextBlock(raw) {
  const lines = raw.replace(/^[ \t]*\n/, '').split('\n');
  const last = lines[lines.length - 1];
  const closingOnOwnLine = last.trim() === '';
  const significant = lines.filter((l, i) => l.trim() !== '' || (i === lines.length - 1 && closingOnOwnLine));
  const indent = Math.min(...significant.map((l) => l.match(/^[ \t]*/)[0].length));
  const stripped = lines.map((l) => (l.trim() === '' ? '' : l.slice(indent).replace(/[ \t]+$/, '')));
  return unescapeJava(stripped.join('\n'));
}

/** The literal arguments of each `repository.save(new DevOpsScript(...))` call. */
function parseLegacyScripts(source) {
  const start = source.indexOf('loadDevOpsScripts');
  if (start === -1) fail('DataInitializer.loadDevOpsScripts not found');
  const body = source.slice(start);
  const marker = 'repository.save(new DevOpsScript(';
  const scripts = [];
  let i = 0;
  while ((i = body.indexOf(marker, i)) !== -1) {
    i += marker.length;
    const args = [];
    let joinNext = false;
    while (i < body.length && !body.startsWith('));', i)) {
      if (body.startsWith('"""', i)) {
        const end = body.indexOf('"""', i + 3);
        args.push(javaTextBlock(body.slice(i + 3, end)));
        i = end + 3;
      } else if (body[i] === '"') {
        let j = i + 1;
        while (body[j] !== '"') j += body[j] === '\\' ? 2 : 1;
        const value = unescapeJava(body.slice(i + 1, j));
        if (joinNext) args[args.length - 1] += value;
        else args.push(value);
        joinNext = false;
        i = j + 1;
      } else if (body[i] === '+') {
        joinNext = true;
        i++;
      } else if (/[0-9]/.test(body[i])) {
        const m = /^[0-9]+/.exec(body.slice(i));
        args.push(Number(m[0]));
        i += m[0].length;
      } else {
        i++;
      }
    }
    // The legacy constructor: (name, description, category, code, usage, version, downloads, lastUpdated).
    if (args.length !== 8 || typeof args[6] !== 'number') {
      fail(`unexpected DevOpsScript constructor shape near "${String(args[0]).slice(0, 60)}"`);
    }
    const [name, description, category, code, usage, version, downloads, lastUpdated] = args;
    scripts.push({
      source: 'DataInitializer',
      name,
      description,
      category,
      version,
      // V20260609_1__enhance_devops_script_tables.sql backfilled these on every pre-existing row.
      difficulty: 'intermediate',
      author: null,
      estimatedTimeMinutes: null,
      prerequisites: null,
      tags: [],
      cloudProviders: [],
      downloads,
      lastUpdated,
      fileName: null,
      usage,
      code,
    });
  }
  return scripts;
}

// ─── 2a. Terraform (terraform_scripts_seed.sql) ──────────────────────────────

const sqlText = (s) => s.replace(/''/g, "'");

function parseTerraformSeed(sql) {
  // One VALUES tuple per INSERT INTO devops_script; the column list is fixed in the file.
  const ROW =
    /\(now\(\), now\(\),\s*'((?:[^']|'')*)',\s*'((?:[^']|'')*)',\s*'([a-z]+)', '([^']*)', '([a-z]+)', '((?:[^']|'')*)', (\d+),\s*'((?:[^']|'')*)',\s*'([a-z]+)', (\d+), '([^']*)',\s*\$(\w*)\$([\s\S]*?)\$\12\$,\s*\$(\w*)\$([\s\S]*?)\$\14\$\);/g;
  const rows = [...sql.matchAll(ROW)];
  const inserts = (sql.match(/INSERT INTO devops_script\b/g) || []).length;
  if (rows.length !== inserts) fail(`parsed ${rows.length} of ${inserts} terraform inserts`);

  /** The (name, value) pairs of an `INSERT INTO <table> ... JOIN (VALUES ...)` association block. */
  const associations = (table) => {
    const from = sql.indexOf(`INSERT INTO ${table}`);
    if (from === -1) fail(`${table} associations not found`);
    const to = sql.indexOf(') AS', from);
    const pairs = new Map();
    for (const m of sql.slice(from, to).matchAll(/\('((?:[^']|'')*)', '([^']*)'\)/g)) {
      const name = sqlText(m[1]);
      if (!pairs.has(name)) pairs.set(name, []);
      pairs.get(name).push(m[2]);
    }
    return pairs;
  };
  const tags = associations('script_tags');
  const providers = associations('script_cloud_providers');

  return rows.map((r) => ({
    source: 'terraform_scripts_seed.sql',
    name: sqlText(r[1]),
    description: sqlText(r[2]),
    category: r[3],
    version: r[4],
    difficulty: r[5],
    author: sqlText(r[6]),
    estimatedTimeMinutes: Number(r[7]),
    prerequisites: sqlText(r[8]),
    tags: tags.get(sqlText(r[1])) ?? [],
    cloudProviders: providers.get(sqlText(r[1])) ?? [],
    downloads: Number(r[10]),
    lastUpdated: r[11],
    fileName: null,
    usage: r[15],
    code: r[13],
  }));
}

// ─── 2b. Bash / Python / Ansible manifests ───────────────────────────────────

function parseFullManifest(kind) {
  const manifest = JSON.parse(read(join(SEED_DIR, `${kind}_scripts_manifest.json`)));
  const codeDir = join(SERVICE, 'resources', ...manifest.codeBaseDir.split('/'));
  return manifest.scripts.map((entry) => ({
    source: `${kind}_scripts_manifest.json`,
    name: entry.name,
    description: entry.description ?? null,
    category: manifest.category,
    version: entry.version || '1.0.0',
    difficulty: entry.difficulty ?? null,
    author: manifest.author || 'XamOps Team',
    estimatedTimeMinutes: entry.estimatedTimeMinutes ?? null,
    prerequisites: entry.prerequisites ?? null,
    tags: entry.tags ?? [],
    cloudProviders: entry.cloudProviders ?? [],
    // DevOpsScriptSeedLoader.buildScript sets none of these three.
    downloads: 0,
    lastUpdated: null,
    fileName: entry.codeFile,
    usage: null,
    code: read(join(codeDir, entry.codeFile)),
  }));
}

// ─── Replay the seeders ──────────────────────────────────────────────────────

const legacy = parseLegacyScripts(read(DATA_INITIALIZER));
const terraform = parseTerraformSeed(read(join(SEED_DIR, 'terraform_scripts_seed.sql')));

const catalog = [...legacy, ...terraform];
const names = new Set(catalog.map((s) => s.name));
const skipped = [];
for (const kind of FULL_MANIFESTS) {
  for (const script of parseFullManifest(kind)) {
    if (names.has(script.name)) {
      skipped.push(`${kind}: ${script.name}`);
      continue;
    }
    names.add(script.name);
    catalog.push(script);
  }
}

for (const s of catalog) {
  if (!s.name || !s.category || !s.code?.trim()) fail(`incomplete script record: ${JSON.stringify(s).slice(0, 120)}`);
}

writeFileSync(OUT, `${JSON.stringify(catalog, null, 2)}\n`);

const count = (pred) => catalog.filter(pred).length;
console.log(
  `Wrote ${catalog.length} scripts to ${OUT}\n` +
    `  legacy ${legacy.length}, terraform ${terraform.length}, ` +
    FULL_MANIFESTS.map((k) => `${k} ${count((s) => s.source === `${k}_scripts_manifest.json`)}`).join(', ') +
    (skipped.length ? `\n  skipped (name already seeded): ${skipped.join('; ')}` : ''),
);
