/**
 * DevOps-in-the-Box demo catalogue (/api/dev_ops_script): the 160 scripts the live site serves,
 * from devOpsScriptCatalog.json, which scripts/generate-devops-demo-catalog.mjs builds from
 * xamops-service's own seed sources. Code, names, descriptions, tags, providers, versions and
 * usage text are the live rows' own.
 *
 * The router loads this module with a dynamic import, so its script bodies (about 310 KB minified,
 * 68 KB gzipped) stay out of the entry chunk and download only when a demo session opens
 * DevOps-in-the-Box.
 *
 * Three things are filled in for the demo because the live rows leave them empty:
 *   • cloudProviders on the 57 legacy scripts, which are untagged. Each gets the clouds its code
 *     names, or multi-cloud when it names none. That is the inference the page already applies to
 *     untagged scripts, so every script sits on the same provider shelf as it does live.
 *   • usage instructions for the bash, python and ansible scripts, which the manifest loader never
 *     sets. They are built from each script's own prerequisites and {{PLACEHOLDER}} variables.
 *   • download counts and last-updated dates, which read 0 and "N/A" (or nothing) live. Both are
 *     derived from the script's name, so they are stable across reloads. DEMO figures.
 */

import catalog from './devOpsScriptCatalog.json';
import { inferProviders } from '../utils/devOpsScriptProvider';

/** One row of the generated catalogue: the seed data exactly as the live database holds it. */
interface CatalogScript {
  source: string;
  name: string;
  description: string | null;
  category: string;
  version: string;
  difficulty: string | null;
  author: string | null;
  estimatedTimeMinutes: number | null;
  prerequisites: string | null;
  tags: string[];
  cloudProviders: string[];
  downloads: number;
  lastUpdated: string | null;
  /** The file the manifest loads the code from; null for the legacy and Terraform rows. */
  fileName: string | null;
  usage: string | null;
  code: string;
}

/** FNV-1a, so the demo figures for a script do not change between reloads. */
function hash(text: string): number {
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  return h >>> 0;
}

const escapeHtml = (text: string) =>
  text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/** The customizable variables a seed script declares: UPPERCASE {{TOKENS}}, never Jinja's {{ vars }}. */
const seedPlaceholders = (code: string) => [...new Set([...code.matchAll(/\{\{([A-Z0-9_]+)\}\}/g)].map((m) => m[1]))];

function runCommand(script: CatalogScript): string {
  const file = script.fileName ?? 'script';
  switch (script.category) {
    case 'bash':
      // 14 of the bash scripts refuse to run without root and say so on their first check.
      return /\bEUID\b/.test(script.code) ? `sudo bash ${file}` : `bash ${file}`;
    case 'python':
      return `python3 ${file}`;
    case 'ansible':
      return `ansible-playbook -i inventory.ini ${file}`;
    default:
      return file;
  }
}

/** Usage steps for a manifest script, from what its manifest entry and code already say. */
function usageFor(script: CatalogScript): string {
  const steps: string[] = [];
  if (script.prerequisites) steps.push(`<strong>Before you start:</strong> ${escapeHtml(script.prerequisites)}`);
  const placeholders = seedPlaceholders(script.code);
  if (placeholders.length) {
    steps.push(
      `Set ${placeholders.map((p) => `<code>{{${p}}}</code>`).join(', ')} to your own values, ` +
        'or use <strong>Customize &amp; Copy</strong> to fill them in here.',
    );
  }
  steps.push(`Run it: <code>${escapeHtml(runCommand(script))}</code>`);
  if (script.category === 'python') steps.push('Add <code>--help</code> to see every option; each one defaults to the value you set above.');
  const time = script.estimatedTimeMinutes ? `<p>Takes about ${script.estimatedTimeMinutes} minutes.</p>` : '';
  return `<ol>${steps.map((s) => `<li>${s}</li>`).join('')}</ol>${time}`;
}

/** A date in the window the script could have last changed in: the legacy set predates the seeds. */
function demoLastUpdated(script: CatalogScript): string {
  const legacy = script.source === 'DataInitializer';
  const from = Date.UTC(legacy ? 2025 : 2026, legacy ? 10 : 5, legacy ? 3 : 15);
  const spanDays = legacy ? 210 : 170;
  const day = hash(`${script.name}#updated`) % spanDays;
  return new Date(from + day * 86_400_000).toISOString().slice(0, 10);
}

export const demoDevOpsScripts = (catalog as CatalogScript[]).map((script, index) => {
  const inferred = inferProviders({ code: script.code });
  const cloudProviders = script.cloudProviders.length > 0
    ? script.cloudProviders
    : inferred.length > 0 ? inferred : ['multi-cloud'];
  const downloads = 18 + (hash(script.name) % 460);
  return {
    id: index + 1,
    name: script.name,
    description: script.description ?? '',
    category: script.category,
    code: script.code,
    usage: script.usage ?? usageFor(script),
    version: script.version,
    tags: script.tags,
    cloudProviders,
    difficulty: script.difficulty,
    author: script.author,
    estimatedTimeMinutes: script.estimatedTimeMinutes,
    prerequisites: script.prerequisites,
    status: 'published',
    downloads,
    downloadCount: downloads,
    lastUpdated: demoLastUpdated(script),
  };
});
