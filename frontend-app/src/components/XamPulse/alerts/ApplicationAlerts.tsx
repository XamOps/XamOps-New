import React from 'react';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useApplicationAlerts } from '../../../hooks/xampulse/useApplicationAlerts';
import { TonePill } from '../ui/ui';
import { BuiltInAlertsCard } from './BuiltInAlertsCard';
/**
 * The app-down alerts every connected account can run: a port that stops listening or a service that crashes while
 * its server is still up, and (off until switched on) request errors, response time or traffic jumps and error bursts
 * in the logs. Same settings as the built-in alerts above; an alert still on its default of off says so.
 */
export const ApplicationAlerts: React.FC<{ emailTo?: string }> = ({ emailTo }) => {
  const ctx = useViewContext();
  const q = useApplicationAlerts(ctx.effectiveAccountIds);
  return (
    <BuiltInAlertsCard q={q} title="App-down alerts" id="xp-app-alerts" hint="Application down while its server is still running" emailTo={emailTo}
      intro={<>
        A port or service that stops is on for every account. The request and log alerts start off: switch one on to watch it.
        {' '}{emailTo ? <>Emails go to <strong>{emailTo}</strong>, unless you choose recipients for an alert.</> : 'No alert email is set yet: choose recipients for an alert.'}
      </>}
      tag={(a) => (a.defaultEnabled === false ? <> <TonePill tone="nodata">Off by default</TonePill></> : null)} />
  );
};
export default ApplicationAlerts;
