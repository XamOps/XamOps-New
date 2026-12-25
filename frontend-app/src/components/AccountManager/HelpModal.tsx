/**
 * The setup guide: per provider, what XamOps creates, what the person setting it up needs, and how
 * long it takes. Plain instructions, not a pitch.
 */
import React from 'react';
import { DialogShell } from '../Accounts/overlays';
import { BTN_SECONDARY, FONT_BODY, FONT_MONO, INK, LINK, MUTED, ProviderLogo, SIZE_MD, type LogoKey } from '../Accounts/kit';

interface HelpModalProps {
  isOpen: boolean;
  onClose: () => void;
}

const Mono: React.FC<{ children: React.ReactNode }> = ({ children }) => <span className={`${FONT_MONO} text-[12px]`}>{children}</span>;

const GUIDES: { logo: LogoKey; title: string; time: string; body: React.ReactNode }[] = [
  {
    logo: 'AWS',
    title: 'Amazon Web Services',
    time: 'About 5 minutes',
    body: (
      <>
        <p>
          A CloudFormation stack creates one IAM role, <Mono>XamOpsReadOnlyRole</Mono> or <Mono>XamOpsReadWriteRole</Mono>,
          that XamOps assumes with an External ID unique to the account. You need permission to create IAM roles and
          CloudFormation stacks. The stack takes 1 to 3 minutes.
        </p>
        <p>
          When the account keeps its own Cost and Usage Report, XamOps then creates the report stack in us-east-1. The first
          report arrives within 24 hours; until then costs come from Cost Explorer.
        </p>
      </>
    ),
  },
  {
    logo: 'GCP',
    title: 'Google Cloud',
    time: 'About 10 minutes',
    body: (
      <>
        <p>
          A Cloud Shell script turns on the APIs XamOps reads and creates the <Mono>xamops</Mono> service account, then saves
          a key file you paste into XamOps. Run it as project Owner, or with Project IAM Admin, Service Account Admin,
          Service Account Key Admin and Service Usage Admin.
        </p>
        <p>
          Costs come from your BigQuery billing export. Share its dataset with the service account as BigQuery Data Viewer.
        </p>
      </>
    ),
  },
  {
    logo: 'Azure',
    title: 'Microsoft Azure',
    time: 'About 10 minutes',
    body: (
      <p>
        A PowerShell script in Azure Cloud Shell creates a service principal with Reader on the subscription, and a storage
        account for the cost export that the service principal can read. You paste the JSON it prints into XamOps.
      </p>
    ),
  },
  {
    logo: 'GitHub',
    title: 'GitHub Actions',
    time: 'About 2 minutes',
    body: (
      <p>
        A personal access token with read access to Actions and commit statuses. For a classic token, the{' '}
        <Mono>repo:status</Mono> scope, or <Mono>repo</Mono> for a private repository.
      </p>
    ),
  },
  {
    logo: 'Jenkins',
    title: 'Jenkins',
    time: 'About 2 minutes',
    body: (
      <p>
        The server’s HTTPS address, a username, and that user’s API token (in Jenkins: your profile, then Configure, then API
        Token).
      </p>
    ),
  },
];

const HelpModal: React.FC<HelpModalProps> = ({ isOpen, onClose }) => (
  <DialogShell
    isOpen={isOpen}
    onClose={onClose}
    width="max-w-[640px]"
    title="Setup guide"
    footer={<button type="button" onClick={onClose} className={`${BTN_SECONDARY} ${SIZE_MD}`}>Close</button>}
  >
    <p className="mb-4">What each connection needs, and what XamOps creates on your side.</p>
    <div className="divide-y divide-[#e4e4e4] rounded border border-[#e4e4e4]">
      {GUIDES.map((g) => (
        <section key={g.logo} className="grid grid-cols-[44px_minmax(0,1fr)] gap-3 px-3.5 py-3">
          <ProviderLogo provider={g.logo} size="lg" />
          <div className="min-w-0 space-y-1.5 text-[13px]">
            <h3 className={`m-0 flex flex-wrap items-baseline gap-x-2 text-[14px] font-semibold ${INK} ${FONT_BODY}`}>
              {g.title}
              <span className={`text-[12px] font-normal ${MUTED}`}>{g.time}</span>
            </h3>
            {g.body}
          </div>
        </section>
      ))}
    </div>

    <h3 className={`mb-1.5 mt-5 text-[14px] font-semibold ${INK} ${FONT_BODY}`}>Billed through Xammer</h3>
    <p className="text-[13px]">
      When Xammer bills your cloud usage, your accounts sit in a dedicated organizational unit (AWS), folder (Google Cloud)
      or management group (Azure) under Xammer’s organization. Invoices come from Xammer with costs broken down by tag or
      label, and your team keeps control of operations through delegated access.
    </p>

    <p className="mt-4 text-[13px]">
      Questions: <a href="mailto:support@xamops.com" className={LINK}>support@xamops.com</a>
    </p>
  </DialogShell>
);

export default HelpModal;
