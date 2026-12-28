import React from 'react';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useSecurityAlerts } from '../../../hooks/xampulse/useSecurityAlerts';
import { BuiltInAlertsCard } from './BuiltInAlertsCard';
/**
 * The security alerts every connected account runs: possible crypto mining, on by default and opening a critical
 * incident. Same settings as the built-in and app-down alerts above.
 */
export const SecurityAlerts: React.FC<{ emailTo?: string }> = ({ emailTo }) => {
  const ctx = useViewContext();
  const q = useSecurityAlerts(ctx.effectiveAccountIds);
  return (
    <BuiltInAlertsCard q={q} title="Security alerts" id="xp-security-alerts" hint="Signs that a server was taken over" emailTo={emailTo}
      intro={<>
        Possible crypto mining is on for every account and opens a critical incident. It only reads what the agent already sends and never runs anything on your servers.
        {' '}{emailTo ? <>Emails go to <strong>{emailTo}</strong>, unless you choose recipients for an alert.</> : 'No alert email is set yet: choose recipients for an alert.'}
      </>} />
  );
};
export default SecurityAlerts;
