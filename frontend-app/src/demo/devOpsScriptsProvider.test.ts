import { describe, it, expect, beforeEach } from 'vitest';
import { resolveDemoResponse } from './demoRouter';
import { DEMO_MODE_KEY, DEMO_ROLE_KEY } from './demoConfig';
import { demoAccounts } from './xamopsMockData';
import catalog from './devOpsScriptCatalog.json';
import { matchesProvider } from '../utils/devOpsScriptProvider';

// Guards the DevOps-in-the-Box catalogue's provider scoping: each cloud's shelf shows its own
// tooling (and the multi-cloud scripts), never another cloud's. `matchesProvider` is the predicate
// useDevOpsScripts applies (it used to be copied here), so the fixture is checked against the
// exact filter the page uses. Regression cover for the all-AWS catalogue that showed EC2/S3/RDS
// scripts under GCP and Azure accounts.
//
// The demo serves the live site's seeded catalogue (devOpsScriptCatalog.json, generated from
// xamops-service's seed sources), so the names below are the live scripts'.

describe('matchesProvider rules', () => {
  it('a multi-cloud script that names clouds stays off the clouds it does not name', () => {
    const vpn = { cloudProviders: ['multi-cloud', 'aws', 'gcp'] };
    expect(matchesProvider(vpn, 'AWS')).toBe(true);
    expect(matchesProvider(vpn, 'GCP')).toBe(true);
    expect(matchesProvider(vpn, 'Azure')).toBe(false);
  });
  it('a script tagged only multi-cloud shows everywhere', () => {
    expect(matchesProvider({ cloudProviders: ['multi-cloud'] }, 'Azure')).toBe(true);
  });
  it('an untagged script is placed by its code', () => {
    expect(matchesProvider({ cloudProviders: [], code: 'import boto3\nec2 = boto3.client("ec2")' }, 'Azure')).toBe(false);
    expect(matchesProvider({ cloudProviders: [], code: 'resource "azurerm_resource_group" "rg" {}' }, 'Azure')).toBe(true);
    expect(matchesProvider({ cloudProviders: [], code: 'gcloud compute instances list' }, 'AWS')).toBe(false);
  });
  it('an untagged script with no recognisable cloud shows everywhere', () => {
    expect(matchesProvider({ cloudProviders: [], code: 'kubectl get pods -A' }, 'GCP')).toBe(true);
  });
});

const read = async (url: string) => {
  const r = resolveDemoResponse(url);
  expect(r, `expected a demo response for ${url}`).not.toBeNull();
  return JSON.parse(await r!.text());
};

describe('DevOps-in-the-Box provider scoping', () => {
  beforeEach(() => {
    sessionStorage.setItem(DEMO_MODE_KEY, 'true');
    sessionStorage.setItem(DEMO_ROLE_KEY, 'ROLE_XAMOPS');
  });

  it('every script declares a provider', async () => {
    const scripts = await read('/api/dev_ops_script');
    expect(scripts.length).toBeGreaterThan(0);
    for (const s of scripts) {
      expect(Array.isArray(s.cloudProviders), `${s.name} has no cloudProviders`).toBe(true);
      expect(s.cloudProviders.length).toBeGreaterThan(0);
      for (const p of s.cloudProviders) {
        expect(['aws', 'azure', 'gcp', 'multi-cloud']).toContain(p);
      }
    }
  });

  it('each provider gets its own scripts, none from another cloud', async () => {
    const scripts = await read('/api/dev_ops_script');

    for (const provider of ['AWS', 'GCP', 'Azure']) {
      const shelf = scripts.filter((s: any) => matchesProvider(s, provider));
      expect(shelf.length, `${provider} shelf is empty`).toBeGreaterThan(0);

      for (const s of shelf) {
        const ok = s.cloudProviders.includes('multi-cloud')
          || s.cloudProviders.includes(provider.toLowerCase());
        expect(ok, `${s.name} leaked onto the ${provider} shelf`).toBe(true);
      }
    }
  });

  it('GCP shows GCP tooling and never AWS or Azure scripts', async () => {
    const scripts = await read('/api/dev_ops_script');
    const names = scripts.filter((s: any) => matchesProvider(s, 'GCP')).map((s: any) => s.name);

    expect(names).toContain('GCP Compute Engine Instance');
    expect(names).toContain('GCP GKE Cluster with Node Pool');
    expect(names).toContain('GCP Unused Disks Finder');
    expect(names).toContain('Cross-Cloud VPN (AWS to GCP)');

    expect(names).not.toContain('AWS EC2 Instance with Best Practices');
    expect(names).not.toContain('EC2 Instance Manager');
    expect(names).not.toContain('Azure Linux VM with Managed Disk');
    // A legacy script: untagged live, placed by the AWS resources its code declares.
    expect(names).not.toContain('AWS S3 Public Bucket');
  });

  it('Azure shows Azure tooling and no AWS or GCP scripts', async () => {
    const scripts = await read('/api/dev_ops_script');
    const names = scripts.filter((s: any) => matchesProvider(s, 'Azure')).map((s: any) => s.name);

    expect(names).toContain('Azure Linux VM with Managed Disk');
    expect(names).toContain('Azure AKS Cluster with System Node Pool');
    expect(names).toContain('Azure Cost Reporter');

    expect(names).not.toContain('AWS EC2 Instance with Best Practices');
    expect(names).not.toContain('GCP Compute Engine Instance');
    // Multi-cloud, but it names AWS and GCP only.
    expect(names).not.toContain('Cross-Cloud VPN (AWS to GCP)');
    expect(names).not.toContain('AWS S3 Public Bucket');
  });

  it('cloud-agnostic scripts appear on all three shelves', async () => {
    const scripts = await read('/api/dev_ops_script');
    for (const provider of ['AWS', 'GCP', 'Azure']) {
      const names = scripts.filter((s: any) => matchesProvider(s, provider)).map((s: any) => s.name);
      expect(names, provider).toContain('Install Docker Engine');
      expect(names, provider).toContain('Deploy Application to Kubernetes');
      // Legacy and untagged live; its code names no cloud.
      expect(names, provider).toContain('Docker Cleanup Script');
    }
  });

  it('each shelf still covers every category pill the page renders', async () => {
    const scripts = await read('/api/dev_ops_script');
    for (const provider of ['AWS', 'GCP', 'Azure']) {
      const cats = new Set(
        scripts.filter((s: any) => matchesProvider(s, provider)).map((s: any) => s.category),
      );
      for (const pill of ['terraform', 'bash', 'python', 'ansible']) {
        expect(cats, `${provider} has no ${pill} script`).toContain(pill);
      }
    }
  });

  it('shows the whole catalogue when no account is selected', async () => {
    const scripts = await read('/api/dev_ops_script');
    expect(scripts.filter((s: any) => matchesProvider(s, undefined))).toHaveLength(scripts.length);
  });

  it('covers every provider present in the demo account list', async () => {
    const scripts = await read('/api/dev_ops_script');
    for (const acc of demoAccounts) {
      const shelf = scripts.filter((s: any) => matchesProvider(s, acc.provider));
      expect(shelf.length, `${acc.name} (${acc.provider}) has no scripts`).toBeGreaterThan(0);
    }
  });
});

describe('DevOps-in-the-Box catalogue matches the live site', () => {
  beforeEach(() => {
    sessionStorage.setItem(DEMO_MODE_KEY, 'true');
    sessionStorage.setItem(DEMO_ROLE_KEY, 'ROLE_XAMOPS');
  });

  it('serves every seeded script, in seed order, with its live code unchanged', async () => {
    const scripts = await read('/api/dev_ops_script');
    // The old stand-in was 13 truncated stubs; the seeders write well over a hundred scripts.
    expect(catalog.length).toBeGreaterThan(100);
    expect(scripts.map((s: any) => s.name)).toEqual(catalog.map((c) => c.name));
    scripts.forEach((s: any, i: number) => {
      expect(s.code, s.name).toBe(catalog[i].code);
      expect(s.category, s.name).toBe(catalog[i].category);
      expect(s.version, s.name).toBe(catalog[i].version);
    });
  });

  it('gives every script a unique id and name, so cards and the customizer key cleanly', async () => {
    const scripts = await read('/api/dev_ops_script');
    expect(new Set(scripts.map((s: any) => s.id)).size).toBe(scripts.length);
    expect(new Set(scripts.map((s: any) => s.name)).size).toBe(scripts.length);
  });

  it('keeps live usage text and writes usage for the scripts the live rows leave blank', async () => {
    const scripts = await read('/api/dev_ops_script');
    scripts.forEach((s: any, i: number) => {
      expect(s.usage, s.name).toBeTruthy();
      if (catalog[i].usage) {
        expect(s.usage, s.name).toBe(catalog[i].usage);
      } else {
        // Built from the script itself: every customizable variable it declares is named.
        for (const [, token] of s.code.matchAll(/\{\{([A-Z0-9_]+)\}\}/g)) {
          expect(s.usage, `${s.name} usage omits {{${token}}}`).toContain(`{{${token}}}`);
        }
      }
    });
  });

  it('tags the untagged legacy scripts with the clouds their code names', async () => {
    const scripts = await read('/api/dev_ops_script');
    const byName = new Map(scripts.map((s: any) => [s.name, s]));
    expect((byName.get('AWS S3 Public Bucket') as any).cloudProviders).toEqual(['aws']);
    expect((byName.get('GCP Storage Bucket') as any).cloudProviders).toEqual(['gcp']);
    expect((byName.get('Docker Cleanup Script') as any).cloudProviders).toEqual(['multi-cloud']);
  });
});
