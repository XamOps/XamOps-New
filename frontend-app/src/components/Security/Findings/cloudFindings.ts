/**
 * Azure and GCP findings in the shape the shared Findings tab (built for AWS) reads.
 *
 * The tab groups findings into misconfigurations by severity, framework, control, category and text,
 * and splits a finding's text as `title — description Remediation: remediation`
 * (`findingsModel.parseFindingText`). The adapters below write that text so each source keeps its
 * own title, description and remediation through the split.
 */
import type { SecurityFinding } from '../../../types/security';
import type { AzureSecurityAssessment } from '../../../types/azureSecurity';
import type { GcpSecurityFinding } from '../../../types/gcpSecurity';
import type { FindingsCloudValue } from './findingsCloud';
import type { SecurityMisconfiguration } from './findingsModel';

const TITLE_SEPARATOR = ' \u2014 ';
const REMEDIATION_MARKER = ' Remediation: ';

/** Keeps a title from being split: it must not contain the separators the text is parsed on. */
const asTitle = (text: string): string =>
  text.replace(/\s*\u2014\s*/g, ' - ').replace(/\s+Remediation:\s+/g, ' remediation: ').replace(/\s+/g, ' ').trim();

/** Joins the parts the way `parseFindingText` reads them back. */
function findingText(title: string, description?: string | null, remediation?: string | null): string {
  let text = asTitle(title);
  const body = (description ?? '').replace(/\s+/g, ' ').trim();
  if (body) text += `${TITLE_SEPARATOR}${body.replace(/\s+Remediation:\s+/g, ' remediation: ')}`;
  const fix = (remediation ?? '').trim();
  if (fix) text += `${REMEDIATION_MARKER}${fix}`;
  return text;
}

/**
 * Defender's remediation is HTML (links, <br>, lists). Plain text only: it comes from an external API
 * and is shown as text, never as markup.
 */
export function htmlToText(html: string | null | undefined): string {
  if (!html) return '';
  const withBreaks = html.replace(/<br\s*\/?>/gi, '\n').replace(/<\/(p|li|div)>/gi, '\n');
  const doc = new DOMParser().parseFromString(withBreaks, 'text/html');
  return (doc.body.textContent ?? '').replace(/[ \t]+\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
}

/** "SOC2 CC6.1" as framework "SOC2" and control "CC6.1". */
function splitSoc2(control: string | null | undefined): Pick<SecurityFinding, 'complianceFramework' | 'controlId'> {
  const value = (control ?? '').trim();
  if (!value) return {};
  const space = value.indexOf(' ');
  return space === -1
    ? { complianceFramework: value }
    : { complianceFramework: value.slice(0, space), controlId: value.slice(space + 1) };
}

/** "IdentityAndAccess" as "Identity and access"; "OPEN_FIREWALL" as "Open firewall". */
export function humanize(value: string | null | undefined): string {
  const raw = (value ?? '').trim();
  if (!raw) return '';
  const words = raw.includes('_') || raw === raw.toUpperCase()
    ? raw.toLowerCase().split(/[_\s]+/)
    : raw.split(/(?=[A-Z])/).map(w => w.toLowerCase());
  const text = words.filter(Boolean).join(' ');
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** The last path segment, which is the resource's own name in an ARM id or a GCP resource name. */
const lastSegment = (path: string): string => {
  const trimmed = path.replace(/\/+$/, '');
  const slash = trimmed.lastIndexOf('/');
  return slash === -1 ? trimmed : trimmed.slice(slash + 1);
};

/** "Microsoft.Compute/virtualMachines" from an ARM resource id; null when the id has no provider. */
export function armResourceType(resourceId: string | null | undefined): string | null {
  const match = /\/providers\/([^/]+)\/([^/]+)(?:\/[^/]+\/([^/]+))?/i.exec(resourceId ?? '');
  if (!match) return /^\/subscriptions\/[^/]+\/?$/i.test(resourceId ?? '') ? 'Subscription' : null;
  return match[3] ? `${match[1]}/${match[2]}/${match[3]}` : `${match[1]}/${match[2]}`;
}

// ─── Azure ───────────────────────────────────────────────────────────────────

/**
 * Defender for Cloud unhealthy assessments as findings: one per affected resource, keyed by its ARM id.
 * Defender's recommendations carry no region, so Regions shows "-".
 */
export function azureAssessmentsToFindings(assessments: readonly AzureSecurityAssessment[]): SecurityFinding[] {
  return assessments.map(a => {
    const resourceId = (a.resourceId || a.resourceName || '').trim();
    return {
      resourceId,
      resourceName: a.resourceName && a.resourceName !== '\u2014' ? a.resourceName : lastSegment(resourceId) || undefined,
      resourceType: armResourceType(resourceId) ?? undefined,
      region: '',
      category: humanize(a.category) || 'Other',
      severity: a.severity,
      description: findingText(a.displayName || a.assessmentId, null, htmlToText(a.remediation)),
      checkId: a.assessmentId || undefined,
      ...splitSoc2(a.complianceControl),
    };
  });
}

export const AZURE_FINDINGS_CLOUD: FindingsCloudValue = {
  cloud: 'Azure',
  accountLabel: 'Subscription',
  learnMoreFor: () => 'https://learn.microsoft.com/en-us/azure/defender-for-cloud/recommendations-reference',
  consoleUrlFor: finding => (/^\/subscriptions\//i.test(finding.resourceId ?? '')
    ? `https://portal.azure.com/#@/resource${finding.resourceId}`
    : null),
};

// ─── GCP ─────────────────────────────────────────────────────────────────────

const SCC_CATEGORY = 'Security Command Center';

/**
 * Security Command Center and Prowler findings as findings. The two differ: a Prowler finding's
 * category is the service and its description is the check, with the framework and control as
 * "Framework / Control"; an SCC finding's category is the finding type (OPEN_FIREWALL) and its
 * description explains it. So an SCC finding's title is its type, and its category is the source.
 */
export function gcpFindingsToFindings(findings: readonly GcpSecurityFinding[]): SecurityFinding[] {
  return findings.map(f => {
    const resourceId = (f.resourceName ?? '').trim();
    const severity = (f.severity ?? '').toUpperCase() === 'SEVERITY_UNSPECIFIED' ? '' : f.severity;
    const control = (f.complianceControl ?? '').trim();
    const slash = control.indexOf(' / ');
    const base = {
      resourceId,
      resourceName: lastSegment(resourceId) || undefined,
      region: '',
      severity,
    };
    if (slash !== -1) {
      const framework = control.slice(0, slash).trim();
      const controlId = control.slice(slash + 3).trim();
      return {
        ...base,
        category: humanize(f.category) || 'Other',
        description: findingText(f.description || controlId),
        complianceFramework: framework || undefined,
        controlId: controlId || undefined,
        checkId: framework === 'Prowler' ? controlId : undefined,
      };
    }
    return {
      ...base,
      category: SCC_CATEGORY,
      description: findingText(humanize(f.category) || 'Finding', f.description),
      checkId: f.category || undefined,
      ...splitSoc2(control),
    };
  });
}

export const GCP_FINDINGS_CLOUD: FindingsCloudValue = {
  cloud: 'GCP',
  accountLabel: 'Project',
  learnMoreFor: (row: SecurityMisconfiguration) => {
    const finding = row.findings[0];
    const checkId = finding?.checkId;
    if (!checkId) return null;
    if (row.category === SCC_CATEGORY) {
      return 'https://cloud.google.com/security-command-center/docs/how-to-remediate-security-health-analytics-findings#'
        + encodeURIComponent(checkId.toLowerCase());
    }
    return `https://hub.prowler.com/check/${encodeURIComponent(checkId)}`;
  },
};
