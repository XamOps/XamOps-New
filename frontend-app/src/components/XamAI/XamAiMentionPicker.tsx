import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Boxes, Cloud, Server } from 'lucide-react';
import { useAccounts } from '../../contexts/AccountContext';
import { xampulseApi } from '../../api/xampulseApi';
import { listGroups } from '../../api/autospottingApi';

/**
 * The @ picker of the message box: type "@" and part of a name to pick an account, a XamPulse host or a Spot group.
 * Picking puts a plain reference in the message ("@prod-web-1 (host i-0abc)"), so XamAI knows exactly which item the
 * question is about. Hosts and Spot groups are read for the selected accounts only, and only while the picker is open.
 */

export interface Mention {
  kind: 'account' | 'host' | 'spotgroup';
  name: string;
  /** What goes in the message after the name, e.g. "host i-0abc". */
  ref: string;
}

/** The "@query" being typed at the end of the text, or null. Exported for tests. */
export function mentionQuery(text: string): string | null {
  const m = text.match(/(?:^|\s)@([\w.:\-]{0,40})$/);
  return m ? m[1] : null;
}

/** Replaces the "@query" at the end of the text with the picked item. Exported for tests. */
export function insertMention(text: string, mention: Mention): string {
  return text.replace(/@([\w.:\-]{0,40})$/, `@${mention.name} (${mention.ref}) `);
}

const ICON = { account: Cloud, host: Server, spotgroup: Boxes } as const;
const KIND = { account: 'Account', host: 'Host', spotgroup: 'Spot group' } as const;

interface AccountLike {
  id: string;
  name: string;
  provider?: string;
  dbId?: number;
}

export const XamAiMentionPicker: React.FC<{
  query: string;
  onPick: (m: Mention) => void;
  onClose: () => void;
  /** Keyboard index, controlled by the message box. */
  active: number;
  onCount: (n: number) => void;
  pickRef: React.MutableRefObject<(() => void) | null>;
}> = ({ query, onPick, onClose, active, onCount, pickRef }) => {
  const ctx = useAccounts() as { accounts?: AccountLike[]; selectedAccountIds: string[] };
  const accounts = useMemo(() => ctx.accounts ?? [], [ctx.accounts]);
  const selected = useMemo(
    () => accounts.filter((a) => ctx.selectedAccountIds.includes(a.id)),
    [accounts, ctx.selectedAccountIds],
  );
  const [hosts, setHosts] = useState<Mention[]>([]);
  const [groups, setGroups] = useState<Mention[]>([]);
  const groupCache = useRef<Mention[] | null>(null);

  useEffect(() => {
    const ids = selected.map((a) => a.dbId).filter((x): x is number => typeof x === 'number');
    if (!ids.length) return undefined;
    let live = true;
    const t = window.setTimeout(() => {
      xampulseApi
        .hosts({ accountIds: ids, q: query || undefined, size: 6 })
        .then((page) => {
          if (live) setHosts(page.items.map((h) => ({ kind: 'host' as const, name: h.name || h.instanceId, ref: `host ${h.instanceId}` })));
        })
        .catch(() => live && setHosts([]));
    }, 200);
    return () => {
      live = false;
      window.clearTimeout(t);
    };
  }, [query, selected]);

  useEffect(() => {
    const aws = selected.find((a) => (a.provider ?? 'AWS').toUpperCase() === 'AWS' && typeof a.dbId === 'number');
    if (!aws || groupCache.current) return undefined;
    let live = true;
    listGroups(aws.dbId as number)
      .then((list) => {
        groupCache.current = list.items.map((g) => ({ kind: 'spotgroup' as const, name: g.name, ref: `Spot group ${g.name}` }));
        if (live) setGroups(groupCache.current);
      })
      .catch(() => {
        groupCache.current = [];
      });
    return () => {
      live = false;
    };
  }, [selected]);

  const q = query.toLowerCase();
  const items = useMemo<Mention[]>(() => {
    const acc = accounts
      .filter((a) => !q || a.name?.toLowerCase().includes(q) || a.id.toLowerCase().includes(q))
      .slice(0, 4)
      .map((a) => ({ kind: 'account' as const, name: a.name || a.id, ref: `account ${a.id}` }));
    const grp = groups.filter((g) => !q || g.name.toLowerCase().includes(q)).slice(0, 4);
    return [...acc, ...hosts.slice(0, 4), ...grp];
  }, [accounts, groups, hosts, q]);

  useEffect(() => onCount(items.length), [items.length, onCount]);
  useEffect(() => {
    pickRef.current = items.length ? () => onPick(items[Math.min(active, items.length - 1)]) : null;
  }, [items, active, onPick, pickRef]);

  if (!items.length) {
    return (
      <div className="xai-mentions" role="listbox" aria-label="Pick an account, host or Spot group">
        <div className="xai-mentions__empty">No matching account, host or Spot group</div>
      </div>
    );
  }
  return (
    <div className="xai-mentions" role="listbox" aria-label="Pick an account, host or Spot group"
      onMouseDown={(e) => e.preventDefault()} onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      {items.map((m, i) => {
        const Icon = ICON[m.kind];
        return (
          <button
            key={`${m.kind}:${m.ref}`}
            type="button"
            role="option"
            aria-selected={i === active}
            className={`xai-mention${i === active ? ' xai-mention--active' : ''}`}
            onClick={() => onPick(m)}
          >
            <Icon size={14} strokeWidth={1.75} aria-hidden />
            <span className="xai-mention__name">{m.name}</span>
            <span className="xai-mention__kind">{KIND[m.kind]}</span>
          </button>
        );
      })}
    </div>
  );
};

export default XamAiMentionPicker;
