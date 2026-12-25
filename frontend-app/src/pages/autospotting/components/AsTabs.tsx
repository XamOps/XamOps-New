import React from 'react';
import { Tab, TabList, Tabs } from 'react-aria-components';
export interface AsTabItem {
  id: string;
  label: React.ReactNode;
  /** Plain text for the accessible name when `label` carries a count. */
  ariaLabel?: string;
}
/**
 * Underline tabs of the mockup: 44px high, a 2px accent underline on the selected tab. Built on react-aria
 * (arrow keys, roving tabindex). Local to the AutoSpotting pages; the shared tab primitive is untouched.
 */
const AsTabs: React.FC<{
  tabs: AsTabItem[];
  selectedKey: string;
  onSelectionChange: (key: string) => void;
  label: string;
  className?: string;
}> = ({ tabs, selectedKey, onSelectionChange, label, className = '' }) => (
  <Tabs selectedKey={selectedKey} onSelectionChange={k => onSelectionChange(String(k))}>
    <TabList aria-label={label} className={`flex gap-1 overflow-x-auto overflow-y-hidden border-b border-neutral-200 ${className}`}>
      {tabs.map(t => (
        <Tab
          key={t.id}
          id={t.id}
          aria-label={t.ariaLabel}
          className={({ isSelected, isFocusVisible }) =>
            [
              '-mb-px flex h-11 cursor-pointer items-center gap-2 whitespace-nowrap border-b-2 px-3.5 text-[13px] font-semibold outline-none transition-colors',
              isSelected ? 'border-indigo-600 text-indigo-700' : 'border-transparent text-neutral-600 hover:border-indigo-200 hover:text-indigo-700',
              isFocusVisible ? 'ring-2 ring-inset ring-indigo-600' : '',
            ].join(' ')
          }
        >
          {t.label}
        </Tab>
      ))}
    </TabList>
  </Tabs>
);
export default AsTabs;
