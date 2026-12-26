import React from 'react';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { usePredefinedAlerts } from '../../../hooks/xampulse/useXamPulseQueries';
import { BuiltInAlertsCard } from './BuiltInAlertsCard';
export { BuiltInAlertsCard } from './BuiltInAlertsCard';
/**
 * The built-in alerts every connected account runs (high CPU, memory, disk, a host or container going down...), with
 * each account's own settings: on or off, the threshold where the alert has one, and email on or off. Reset puts an
 * alert back to its defaults. Emails go to the account's primary user unless recipients are chosen for an alert, as
 * for the rules below.
 *
 * emailTo: who that is, for a sentence (defaultRecipients): the primary user, else the account's alert email.
 */
export const PredefinedAlerts: React.FC<{ emailTo?: string }> = ({ emailTo }) => {
  const ctx = useViewContext();
  const q = usePredefinedAlerts(ctx.effectiveAccountIds);
  return (
    <BuiltInAlertsCard q={q} title="Built-in alerts" id="xp-predefined" hint="Run on every connected server automatically" emailTo={emailTo}
      intro={<>
        Change a threshold, switch an alert off, or turn its email off for this account. <em>Reset</em> puts it back to the default.
        {' '}{emailTo ? <>Emails go to <strong>{emailTo}</strong>, unless you choose recipients for an alert.</> : 'No alert email is set yet: choose recipients for an alert, or turn on email for any rule below to set one.'}
      </>} />
  );
};
export default PredefinedAlerts;
