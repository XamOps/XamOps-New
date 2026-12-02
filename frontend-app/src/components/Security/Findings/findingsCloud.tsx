import React, { createContext, useContext } from 'react';
import type { SecurityFinding } from '../../../types/security';
import type { SecurityMisconfiguration } from './findingsModel';

export type FindingsCloud = 'AWS' | 'Azure' | 'GCP';

/**
 * What the shared Findings tab needs to know about the cloud it is showing.
 *
 * The tab was built for AWS: its icons are AWS service marks, its remediation guides and CLI fixes are
 * for XamOps' own AWS checks, and its resource drawer links to the AWS console. On Azure and GCP those
 * would be wrong rather than missing, so the components read the cloud from here and use the
 * provider's own links instead. AWS is the default, so the AWS page needs no provider.
 */
export interface FindingsCloudValue {
  cloud: FindingsCloud;
  /** What the account is called on this cloud: Account, Subscription, Project. */
  accountLabel: string;
  /** Where the provider documents the fix for a row. Not used on AWS, which has its own guides. */
  learnMoreFor?: (row: SecurityMisconfiguration) => string | null;
  /** The provider console page for a resource. Not used on AWS. */
  consoleUrlFor?: (finding: SecurityFinding) => string | null;
}

const AWS_DEFAULT: FindingsCloudValue = { cloud: 'AWS', accountLabel: 'Account' };

const FindingsCloudContext = createContext<FindingsCloudValue>(AWS_DEFAULT);

export const FindingsCloudProvider: React.FC<{ value: FindingsCloudValue; children: React.ReactNode }> = ({
  value, children,
}) => <FindingsCloudContext.Provider value={value}>{children}</FindingsCloudContext.Provider>;

export const useFindingsCloud = (): FindingsCloudValue => useContext(FindingsCloudContext);
