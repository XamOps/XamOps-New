import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import type { GcpContainerVulnerability, GcpIamDrift } from '../../types/gcpSecurity';
import { usePaged } from '../Dspm/dspmShared';
import { MAX_SEARCH } from '../Dspm/datastores/datastoreFilters';
import { TH } from '../Dspm/datastores/drawer/TabParts';
import { LevelLabel } from '../Dspm/datastores/ui/Chips';
import { EmptyState } from '../Dspm/datastores/ui/EmptyState';
import { SearchInput } from '../Dspm/datastores/ui/SearchInput';
import { TableFooter } from '../Dspm/datastores/ui/TableFooter';
import { severityCode, severityName } from '../Security/Findings/findingsModel';

const TD = 'px-4 py-3 align-middle text-xs text-[rgba(0,0,0,0.75)]';

/** The frame the AWS Findings table uses: header bar with Export, an optional notice, the table, paging. */
const TableFrame: React.FC<{
  title: string;
  subtitle: string;
  search: string;
  onSearch: (value: string) => void;
  onExport: () => void;
  exportDisabled: boolean;
  error: string | null;
  onRetry: () => void;
  children: React.ReactNode;
  footer: React.ReactNode;
}> = ({ title, subtitle, search, onSearch, onExport, exportDisabled, error, onRetry, children, footer }) => (
  <div className="space-y-5">
    <div>
      <h1 className="text-lg font-bold text-[rgba(0,0,0,0.88)]">{title}</h1>
      <p className="mt-0.5 text-[11px] text-[rgba(0,0,0,0.5)]">{subtitle}</p>
    </div>
    <SearchInput value={search} onChange={onSearch} placeholder="Search" maxLength={MAX_SEARCH} className="w-60" />
    <section className="min-w-0 rounded-2xl border border-[rgba(0,0,0,0.08)] bg-white">
      <header className="flex items-center border-b border-[rgba(0,0,0,0.06)] px-4 py-2.5">
        <div className="ml-auto">
          <button
            type="button"
            onClick={onExport}
            disabled={exportDisabled}
            className="inline-flex items-center gap-1.5 rounded-lg border border-[rgba(0,0,0,0.12)] bg-white px-3 py-1.5 text-xs font-semibold text-[rgba(0,0,0,0.7)] transition-colors hover:bg-[rgba(0,0,0,0.03)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[rgba(0,0,0,0.25)] disabled:cursor-not-allowed disabled:opacity-50"
          >
            <Icon icon="mdi:tray-arrow-down" width={14} />
            Export
          </button>
        </div>
      </header>
      {error && (
        <div role="alert" className="flex items-start gap-2 border-b border-[rgba(0,0,0,0.06)] bg-amber-50 px-5 py-3 text-xs text-amber-800">
          <Icon icon="mdi:alert-outline" width={14} className="mt-0.5 flex-shrink-0" />
          <span className="flex-1">Could not load this list ({error}).</span>
          <button type="button" onClick={onRetry} className="font-semibold underline">Retry</button>
        </div>
      )}
      <div className="overflow-x-auto">{children}</div>
      {footer}
    </section>
  </div>
);

const RISK_LABELS: Record<string, { label: string; level: string }> = {
  PUBLIC_ACCESS: { label: 'Public access', level: 'CRITICAL' },
  SA_PRIMITIVE_ROLE: { label: 'Service account over-privileged', level: 'HIGH' },
  PRIMITIVE_ROLE: { label: 'Primitive role', level: 'MEDIUM' },
};

interface IamProps {
  iamDrift: GcpIamDrift[];
  loading: boolean;
  error: string | null;
  onRetry: () => void;
  onExport: () => void;
}

/** Over-privileged or public IAM bindings on the project, one row per binding. */
export const GcpIamDriftTable: React.FC<IamProps> = ({ iamDrift, loading, error, onRetry, onExport }) => {
  const [search, setSearch] = useState('');
  const rows = useMemo(() => iamDrift.flatMap(drift => (drift.driftDetails || []).map((d, i) => ({
    key: `${drift.resourceName}|${d.member}|${d.role}|${i}`,
    resource: drift.resourceName,
    ...d,
  }))), [iamDrift]);
  const needle = search.trim().toLowerCase();
  const filtered = useMemo(() => (needle === '' ? rows : rows.filter(r =>
    `${r.member} ${r.role} ${r.resource}`.toLowerCase().includes(needle))), [rows, needle]);
  const paged = usePaged(filtered, needle);

  return (
    <TableFrame
      title="IAM Policy Drift"
      subtitle="Over-privileged or publicly exposed IAM bindings on this project. Replace primitive roles with least-privilege predefined roles and remove public members."
      search={search}
      onSearch={setSearch}
      onExport={onExport}
      exportDisabled={loading || rows.length === 0}
      error={!loading ? error : null}
      onRetry={onRetry}
      footer={!loading && !error && (
        <TableFooter page={paged.page} pageSize={paged.size} total={paged.total} onPage={paged.setPage} onPageSize={paged.setSize} />
      )}
    >
      <table className="w-full text-left">
        <thead>
          <tr className="border-b border-[rgba(0,0,0,0.06)] bg-[rgba(0,0,0,0.015)]">
            {['Member', 'Role', 'Risk', 'Resource'].map(h => <th key={h} scope="col" className={`${TH} whitespace-nowrap px-4`}>{h}</th>)}
          </tr>
        </thead>
        <tbody>
          {loading && (
            <tr><td colSpan={4} className="px-4 py-12 text-center text-xs text-[rgba(0,0,0,0.4)]">Loading IAM bindings…</td></tr>
          )}
          {!loading && !error && filtered.length === 0 && (
            <tr><td colSpan={4}>
              {rows.length === 0 ? <EmptyState title="No IAM policy drift found." /> : <EmptyState title="No matches" body="Try a different search." />}
            </td></tr>
          )}
          {!loading && paged.items.map(r => {
            const risk = RISK_LABELS[r.status] ?? { label: r.status, level: null };
            return (
              <tr key={r.key} className="border-b border-[rgba(0,0,0,0.04)] hover:bg-[rgba(0,0,0,0.015)]">
                <td className={`${TD} break-all font-semibold text-[rgba(0,0,0,0.85)]`}>{r.member}</td>
                <td className={TD}><span className="rounded bg-[rgba(0,0,0,0.05)] px-1.5 py-0.5 font-mono text-[11px]">{r.role}</span></td>
                <td className={TD}><LevelLabel level={risk.level} label={risk.label} /></td>
                <td className={`${TD} max-w-[18rem] truncate`} title={r.resource}>{r.resource || '-'}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </TableFrame>
  );
};

const VULN_RANK: Readonly<Record<string, number>> = { CRITICAL: 0, HIGH: 1, MEDIUM: 2, LOW: 3 };

interface VulnProps {
  vulnerabilities: GcpContainerVulnerability[];
  loading: boolean;
  error: string | null;
  onRetry: () => void;
  onExport: () => void;
}

/** CVEs Artifact Analysis found in the project's container images, highest severity first. */
export const GcpVulnerabilitiesTable: React.FC<VulnProps> = ({ vulnerabilities, loading, error, onRetry, onExport }) => {
  const [search, setSearch] = useState('');
  const rows = useMemo(() => [...vulnerabilities].sort((a, b) =>
    (VULN_RANK[severityCode(a.severity) ?? ''] ?? 4) - (VULN_RANK[severityCode(b.severity) ?? ''] ?? 4)),
  [vulnerabilities]);
  const needle = search.trim().toLowerCase();
  const filtered = useMemo(() => (needle === '' ? rows : rows.filter(v =>
    `${v.cveId} ${v.packageName} ${v.imageName}`.toLowerCase().includes(needle))), [rows, needle]);
  const paged = usePaged(filtered, needle);

  return (
    <TableFrame
      title="Container Vulnerabilities"
      subtitle="CVEs detected by Artifact Analysis in container images stored in this project. Rebuild images with patched packages to remediate."
      search={search}
      onSearch={setSearch}
      onExport={onExport}
      exportDisabled={loading || rows.length === 0}
      error={!loading ? error : null}
      onRetry={onRetry}
      footer={!loading && !error && (
        <TableFooter page={paged.page} pageSize={paged.size} total={paged.total} onPage={paged.setPage} onPageSize={paged.setSize} />
      )}
    >
      <table className="w-full text-left">
        <thead>
          <tr className="border-b border-[rgba(0,0,0,0.06)] bg-[rgba(0,0,0,0.015)]">
            {['CVE', 'Severity', 'Package', 'Image'].map(h => <th key={h} scope="col" className={`${TH} whitespace-nowrap px-4`}>{h}</th>)}
          </tr>
        </thead>
        <tbody>
          {loading && (
            <tr><td colSpan={4} className="px-4 py-12 text-center text-xs text-[rgba(0,0,0,0.4)]">Loading vulnerabilities…</td></tr>
          )}
          {!loading && !error && filtered.length === 0 && (
            <tr><td colSpan={4}>
              {rows.length === 0 ? <EmptyState title="No container vulnerabilities found." /> : <EmptyState title="No matches" body="Try a different search." />}
            </td></tr>
          )}
          {!loading && paged.items.map((v, i) => {
            const code = severityCode(v.severity);
            return (
              <tr key={`${v.cveId}|${v.packageName}|${v.imageName}|${i}`} className="border-b border-[rgba(0,0,0,0.04)] hover:bg-[rgba(0,0,0,0.015)]">
                <td className={`${TD} font-mono font-semibold text-[rgba(0,0,0,0.85)]`} title={v.description || undefined}>{v.cveId || '-'}</td>
                <td className={TD}><LevelLabel level={code} label={code ? severityName(code) : null} /></td>
                <td className={TD}>{v.packageName || '-'}{v.version ? ` (${v.version})` : ''}</td>
                <td className={`${TD} max-w-[22rem] truncate`} title={v.imageName}>{v.imageName || '-'}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </TableFrame>
  );
};
