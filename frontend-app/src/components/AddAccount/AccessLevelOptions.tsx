/**
 * The access-level choice, saying what each level lets XamOps do rather than "operational
 * actions", with the exact permissions one click away instead of behind a modal.
 */
import React from 'react';
import { FONT_MONO, INK, KeyValueList, MUTED, OptionCard } from '../Accounts/kit';
import type { AccessType } from '../../types/addAccount';

const Bullets: React.FC<{ items: string[] }> = ({ items }) => (
  <ul className={`m-0 mt-1.5 list-disc space-y-0.5 pl-4 text-[12.5px] ${MUTED}`}>
    {items.map((i) => <li key={i}>{i}</li>)}
  </ul>
);

const Legend: React.FC = () => <legend className={`mb-1.5 block text-[13px] font-semibold ${INK}`}>Access level</legend>;

export const AwsAccessOptions: React.FC<{ value: AccessType; onChange: (v: AccessType) => void }> = ({ value, onChange }) => (
  <fieldset className="m-0 mb-4 border-0 p-0">
    <Legend />
    <div className="grid gap-2">
      <OptionCard
        name="aws-access"
        value="read-only"
        checked={value === 'read-only'}
        onSelect={() => onChange('read-only')}
        title="Read-only"
        tag="Recommended"
        description="XamOps sees costs, usage and inventory. It can’t change anything."
      >
        <Bullets items={['Cost reports and rightsizing advice', 'Inventory across every region']} />
      </OptionCard>
      <OptionCard
        name="aws-access"
        value="read-write"
        checked={value === 'read-write'}
        onSelect={() => onChange('read-write')}
        title="Read and write"
        description="Everything in read-only, plus the write access XamOps automation uses once you turn it on."
      >
        <Bullets
          items={[
            'EC2 and Auto Scaling changes, for AutoSpotting and CloudSitter schedules',
            'RDS, Lambda, ECS and EKS changes, and admin on EKS clusters',
            'IAM user management',
          ]}
        />
      </OptionCard>
    </div>
    <details className="mt-2 text-[13px]">
      <summary className={`cursor-pointer select-none ${MUTED} hover:text-[#111]`}>See the exact permissions</summary>
      <p className={`mb-1 mt-2 text-[12.5px] ${MUTED}`}>Both levels attach the AWS managed policy below.</p>
      <KeyValueList
        className="mb-3"
        rows={[{ label: 'ReadOnlyAccess', value: 'arn:aws:iam::aws:policy/ReadOnlyAccess', mono: true }]}
      />
      <p className={`mb-1 text-[12.5px] ${MUTED}`}>Read and write adds these inline policies.</p>
      <KeyValueList
        className="mb-0"
        rows={[
          { label: 'EC2 and AutoSpotting', value: 'Start, stop, modify and terminate EC2 instances; Spot Fleet, Auto Scaling groups and launch templates.' },
          { label: 'Resource writes', value: 'RDS start, stop and snapshot; Lambda code and configuration; ECS services; EKS node group scaling; S3 objects; CloudWatch alarms and dashboards; SNS and SQS; budgets.' },
          { label: 'EKS admin', value: <>Adds the XamOps role to <span className={FONT_MONO}>system:masters</span> in each cluster’s aws-auth ConfigMap.</> },
          { label: 'IAM users', value: 'Create and delete IAM users, and manage their access keys, policies and login profiles.' },
        ]}
      />
    </details>
  </fieldset>
);

export const GcpAccessOptions: React.FC<{ value: AccessType; onChange: (v: AccessType) => void }> = ({ value, onChange }) => (
  <fieldset className="m-0 mb-4 border-0 p-0">
    <Legend />
    <div className="grid gap-2">
      <OptionCard
        name="gcp-access"
        value="read-only"
        checked={value === 'read-only'}
        onSelect={() => onChange('read-only')}
        title="Read-only"
        tag="Recommended"
        description="XamOps reads costs, usage and inventory. AutoSpotting can plan, but not convert."
      />
      <OptionCard
        name="gcp-access"
        value="read-write"
        checked={value === 'read-write'}
        onSelect={() => onChange('read-write')}
        title="Read and write"
        description="Adds two custom roles for Spot automation, scheduling and rightsizing, and Service Account User on individual service accounts, never project-wide."
      >
        <p className={`m-0 mt-1.5 text-[12.5px] ${MUTED}`}>
          Whoever runs the script also needs Role Administrator and Compute Viewer. Owner includes both.
        </p>
      </OptionCard>
    </div>
  </fieldset>
);
