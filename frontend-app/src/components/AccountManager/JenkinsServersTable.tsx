import React from 'react';
import { Link } from 'react-router-dom';
import { Icon } from '@iconify/react';
import { ExternalLink } from 'lucide-react';
import type { JenkinsConfig } from '../../types/accountManager';

interface JenkinsServersTableProps {
  jenkinsConfigs: JenkinsConfig[];
  isLoading: boolean;
  onRemove: (config: JenkinsConfig) => void;
}

const isSafeDashboardUrl = (value: string): boolean => {
  try {
    const parsed = new URL(value);
    return (parsed.protocol === 'https:' || parsed.protocol === 'http:')
      && !parsed.username && !parsed.password && !parsed.search && !parsed.hash;
  } catch {
    return false;
  }
};

const JenkinsServersTable: React.FC<JenkinsServersTableProps> = ({ jenkinsConfigs, isLoading, onRemove }) => {
  return (
    <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl shadow-sm overflow-hidden">
      <div className="flex items-center justify-between px-6 py-4 border-b border-[rgba(0,0,0,0.06)]">
        <div className="flex items-center gap-3">
          <div className="w-8 h-8 bg-indigo-50 border border-indigo-100 rounded-lg flex items-center justify-center">
            <Icon icon="mdi:server-outline" width={16} color="#4F46E5" />
          </div>
          <div>
            <h2 className="text-sm font-bold text-[rgba(0,0,0,0.88)] leading-tight">Configured Jenkins Servers</h2>
            <p className="text-[10px] font-medium text-[rgba(0,0,0,0.4)] uppercase tracking-wider">Pipeline Automation Center</p>
          </div>
        </div>
        <Link
          to="/add-account"
          className="flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] hover:bg-black text-white rounded-md transition-colors"
        >
          <Icon icon="mdi:plus" width={14} />
          Add Server
        </Link>
      </div>

      {isLoading && (
        <div className="p-6 space-y-2">
          {[1, 2].map(i => <div key={i} className="h-14 bg-[rgba(0,0,0,0.06)] rounded-xl animate-pulse" />)}
        </div>
      )}

      {!isLoading && jenkinsConfigs.length === 0 && (
        <div className="flex flex-col items-center justify-center py-16 px-6 text-center">
          <div className="w-14 h-14 bg-[rgba(0,0,0,0.04)] border border-[rgba(0,0,0,0.08)] rounded-xl flex items-center justify-center mb-4">
            <Icon icon="mdi:server-outline" width={28} color="rgba(0,0,0,0.3)" />
          </div>
          <h3 className="text-sm font-bold text-[rgba(0,0,0,0.7)] mb-1">No Jenkins Servers Configured</h3>
          <p className="text-sm text-[rgba(0,0,0,0.4)] max-w-xs">Connect a server to start monitoring build jobs.</p>
        </div>
      )}

      {!isLoading && jenkinsConfigs.length > 0 && (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead>
              <tr className="bg-[rgba(0,0,0,0.02)] border-b border-[rgba(0,0,0,0.06)] text-left">
                {['Server URL', 'Username', 'Status', ''].map((h, idx) => (
                  <th
                    key={`${h}-${idx}`}
                    className={`px-4 py-3 text-xs font-semibold text-[rgba(0,0,0,0.4)] uppercase tracking-wider whitespace-nowrap ${idx === 3 ? 'text-right' : ''}`}
                  >
                    {h}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody className="divide-y divide-[rgba(0,0,0,0.04)]">
              {jenkinsConfigs.map((config) => {
                const blocked = config.connectionStatus === 'BLOCKED' || !isSafeDashboardUrl(config.jenkinsUrl);
                const synced = config.connectionStatus === 'SYNCED';
                const statusMessage = config.statusMessage
                  || (blocked ? 'This saved Jenkins URL has an unsupported format.' : null);
                return (
                  <tr key={config.id} className="hover:bg-[rgba(0,0,0,0.025)] transition-colors">
                    <td className="px-4 py-3.5 whitespace-nowrap">
                      <div className="flex items-center gap-3">
                        <div className={`w-9 h-9 rounded-xl border flex items-center justify-center flex-shrink-0 ${blocked ? 'bg-rose-50 border-rose-100' : 'bg-indigo-50 border-indigo-100'}`}>
                          <Icon icon={blocked ? 'mdi:shield-alert-outline' : 'mdi:server-outline'} width={16} color={blocked ? '#E11D48' : '#4F46E5'} />
                        </div>
                        <div>
                          <p className="font-bold text-[rgba(0,0,0,0.88)] leading-tight">{config.jenkinsUrl}</p>
                          {!blocked ? (
                            <a
                              href={config.jenkinsUrl}
                              target="_blank"
                              rel="noopener noreferrer"
                              className="inline-flex items-center gap-1 text-[10px] font-bold text-indigo-600 hover:text-indigo-700 mt-0.5 uppercase tracking-wider"
                            >
                              Open Dashboard
                              <ExternalLink className="w-2.5 h-2.5" />
                            </a>
                          ) : (
                            <p className="text-[10px] font-semibold text-rose-600 mt-0.5">Outbound requests disabled</p>
                          )}
                        </div>
                      </div>
                    </td>
                    <td className="px-4 py-3.5 whitespace-nowrap">
                      <code className="text-[11px] font-mono font-semibold px-2 py-1 bg-[rgba(0,0,0,0.04)] text-[rgba(0,0,0,0.6)] rounded-lg border border-[rgba(0,0,0,0.08)]">
                        {config.username}
                      </code>
                    </td>
                    <td className="px-4 py-3.5 min-w-[220px]">
                      <span className={`inline-flex items-center gap-1.5 px-2 py-1 rounded-full border text-[10px] font-bold uppercase tracking-wider ${
                        blocked
                          ? 'bg-rose-50 border-rose-200 text-rose-700'
                          : synced
                            ? 'bg-emerald-50 border-emerald-200 text-emerald-700'
                            : 'bg-slate-50 border-slate-200 text-slate-600'
                      }`}>
                        <span className={`w-1.5 h-1.5 rounded-full ${blocked ? 'bg-rose-500' : synced ? 'bg-emerald-500' : 'bg-slate-400'}`} />
                        {blocked ? 'Blocked' : synced ? 'Synced' : 'Configured'}
                      </span>
                      {statusMessage && (
                        <p className="mt-1 text-[11px] leading-snug text-rose-600">{statusMessage}</p>
                      )}
                    </td>
                    <td className="px-4 py-3.5 whitespace-nowrap text-right">
                      <button
                        onClick={() => onRemove(config)}
                        title="Remove Server"
                        className="h-8 w-8 rounded-lg bg-rose-50 border border-rose-100 text-rose-500 hover:bg-rose-500 hover:text-white hover:border-rose-500 transition-all flex items-center justify-center ml-auto"
                      >
                        <Icon icon="mdi:trash-can-outline" width={14} />
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
};

export default JenkinsServersTable;
