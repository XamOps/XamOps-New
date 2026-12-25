import React, { useState } from 'react';
import { Icon } from '@iconify/react';
/** The short form of a long group name: the start and the end are kept, the middle is cut. The full name is the tooltip and the copy value. */
export function shortName(name: string, max = 28): string {
  if (name.length <= max) return name;
  const tail = 8;
  return `${name.slice(0, max - tail - 1)}\u2026${name.slice(-tail)}`;
}
export const CopyNameButton: React.FC<{ value: string; label?: string }> = ({ value, label = 'group name' }) => {
  const [done, setDone] = useState(false);
  return (
    <button
      type="button"
      aria-label={`Copy ${label} ${value}`}
      title={done ? 'Copied' : `Copy ${label}`}
      onClick={e => {
        e.stopPropagation();
        void navigator.clipboard?.writeText(value);
        setDone(true);
        window.setTimeout(() => setDone(false), 1500);
      }}
      className="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded text-neutral-500 hover:bg-neutral-100 hover:text-neutral-900 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900"
    >
      <Icon icon={done ? 'mdi:check' : 'mdi:content-copy'} width={13} aria-hidden="true" />
    </button>
  );
};
/** Mono name, shortened when long, with a copy button. */
const ShortName: React.FC<{ name: string; max?: number }> = ({ name, max }) => (
  <span className="inline-flex min-w-0 items-center gap-1">
    <span title={name} className="min-w-0 truncate font-mono text-[12px] font-semibold">{shortName(name, max)}</span>
    <CopyNameButton value={name} />
  </span>
);
export default ShortName;
/** The shortened name as plain text, for use inside a button. */
export const ShortNameText: React.FC<{ name: string; max?: number }> = ({ name, max }) => <>{shortName(name, max)}</>;
/** The copy button alone. */
export const CopyOnly: React.FC<{ name: string }> = ({ name }) => <CopyNameButton value={name} />;
