import React from 'react';
import { formatISTPrecise, formatUtcExact } from '../../../utils/timeUtils';

/** An instant shown in IST, with the exact UTC value in the tooltip so it can be matched to logs and CloudTrail. */
export const IstTime: React.FC<{ value: string | null | undefined; fallback?: string }> = ({ value, fallback = '--' }) => {
  const ist = formatISTPrecise(value);
  if (!ist) return <>{value || fallback}</>;
  return (
    <time dateTime={value ?? undefined} title={formatUtcExact(value)}>
      {ist}
    </time>
  );
};

export default IstTime;
