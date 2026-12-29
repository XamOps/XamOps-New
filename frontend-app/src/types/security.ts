/**
 * Security Types
 *
 * TypeScript interfaces for security findings, prowler status, and related data
 */

export interface SecurityFinding {
  resourceId: string;
  region: string;
  category: string;
  severity: 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW' | string;
  description: string;
  complianceFramework?: string;
  controlId?: string;
  /**
   * A short name to show in place of `resourceId`, which on Azure and GCP is a long unique path
   * (an ARM id, a GCP full resource name). AWS findings do not set it.
   */
  resourceName?: string;
  /** The resource's type when the source states it (Azure ARM type). */
  resourceType?: string;
  /** The provider's id for the check (Defender assessment key, Prowler check id). */
  checkId?: string;
  /** The XamPulse incident this finding opened or joined, when it has one. */
  xpIncidentId?: number | null;
}

export interface ProwlerStatus {
  status: 'RUNNING' | 'COMPLETED' | 'FAILED' | 'UNKNOWN';
  message?: string;
  error?: string;
  findingsCount?: number;
  startTime?: string;
  endTime?: string;
}

export interface SeverityCounts {
  Critical: number;
  High: number;
  Medium: number;
  Low: number;
}

export type SeverityLevel = 'Critical' | 'High' | 'Medium' | 'Low';

export interface SecurityState {
  isLoading: boolean;
  isRefreshing: boolean;
  isExporting: boolean;
  findings: SecurityFinding[];
  openSeverities: SeverityLevel[];
  selectedCompliance: string;
  prowlerStatus: ProwlerStatus;
}
