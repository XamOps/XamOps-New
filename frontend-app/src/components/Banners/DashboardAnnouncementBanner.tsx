import React, { useCallback, useEffect, useState } from 'react';
import { Icon } from '@iconify/react';
import { AnimatePresence, motion } from 'framer-motion';
import { Button, Tooltip, TooltipTrigger, OverlayArrow } from 'react-aria-components';
import clsx from 'clsx';
import { useAuth } from '../../contexts/AuthContext';
import { useTheme } from '../../contexts/ThemeContext';
import { type ClientBanner, fetchMyBanners } from './bannerApi';

const dismissKey = (userKey: string) => `xamops_dismissed_banners_${userKey}`;

const readDismissed = (userKey: string): number[] => {
  try {
    const parsed = JSON.parse(localStorage.getItem(dismissKey(userKey)) || '[]');
    return Array.isArray(parsed) ? parsed.filter((n): n is number => typeof n === 'number') : [];
  } catch {
    return [];
  }
};

/**
 * Seconds for one pass of the ticker. The text travels the strip width plus its own length, so
 * the duration grows with the body to keep the speed roughly constant (~70px/s at 12px text).
 */
const marqueeSeconds = (text: string) => Math.max(10, (800 + text.length * 6.5) / 70);

/**
 * Announcement banners a BillOps admin sent to this client, shown above the dashboard.
 * Each is a compact strip: the heading stays fixed on the left and the body scrolls across the
 * rest of the strip. Hovering or focusing the strip shows the full body in a tooltip.
 * Dismissing hides a banner for this user on this browser.
 */
const DashboardAnnouncementBanner: React.FC = () => {
  const { userProfile, authReady } = useAuth();
  const { theme } = useTheme();
  const dark = theme === 'dark';
  const userKey = String(userProfile?.id ?? userProfile?.email ?? 'anon');

  const [banners, setBanners] = useState<ClientBanner[]>([]);
  const [dismissed, setDismissed] = useState<number[]>(() => readDismissed(userKey));

  const load = useCallback(async () => {
    try {
      setBanners(await fetchMyBanners());
    } catch {
      // A banner is never worth an error on the dashboard.
      setBanners([]);
    }
  }, []);

  useEffect(() => {
    if (!authReady) return;
    load();
    // Refetch when an admin switches the impersonated user or tenant.
    window.addEventListener('account-changed', load);
    return () => window.removeEventListener('account-changed', load);
  }, [authReady, load]);

  useEffect(() => { setDismissed(readDismissed(userKey)); }, [userKey]);

  const dismiss = (id: number) => {
    const next = Array.from(new Set([...dismissed, id]));
    setDismissed(next);
    localStorage.setItem(dismissKey(userKey), JSON.stringify(next));
  };

  const visible = banners.filter(b => !dismissed.includes(b.id));
  if (visible.length === 0) return null;

  return (
    <div className="px-6 pt-3 space-y-1.5">
      <AnimatePresence initial={false}>
        {visible.map(b => {
          // The ticker is one line, so newlines in the body become spaces there.
          const tickerText = b.body.replace(/\s+/g, ' ').trim();
          return (
            <motion.div
              key={b.id}
              layout
              initial={{ opacity: 0, y: -6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, height: 0 }}
              transition={{ duration: 0.2, ease: 'easeOut' }}
              className={clsx(
                'rounded-lg border overflow-hidden shadow-sm',
                dark ? 'bg-slate-900 border-blue-900/60' : 'bg-blue-50/70 border-blue-200'
              )}
            >
              <div className="flex items-center gap-1 pr-1">
                <TooltipTrigger delay={250}>
                  <Button
                    aria-label={b.heading}
                    className="group flex-1 flex items-center gap-2.5 pl-3 pr-2 py-1.5 min-w-0 text-left cursor-default outline-none rounded-lg data-[focus-visible]:ring-2 data-[focus-visible]:ring-blue-400"
                  >
                    <span className={clsx(
                      'w-5 h-5 rounded-md flex items-center justify-center flex-shrink-0',
                      dark ? 'bg-blue-500/15' : 'bg-blue-100'
                    )}>
                      <Icon icon="mdi:bullhorn-outline" width={13} className={dark ? 'text-blue-300' : 'text-blue-600'} />
                    </span>
                    <span className={clsx(
                      'text-[12px] font-semibold truncate flex-shrink-0 max-w-[40%]',
                      dark ? 'text-slate-100' : 'text-blue-900'
                    )}>
                      {b.heading}
                    </span>
                    <span
                      aria-hidden
                      className={clsx('h-3.5 w-px flex-shrink-0', dark ? 'bg-blue-800' : 'bg-blue-200')}
                    />
                    {/* Ticker. Fades at both edges; pauses on hover. With reduced motion it
                        stays still and truncates, and the tooltip still shows the full body. */}
                    <span
                      aria-hidden
                      className="relative flex-1 min-w-0 overflow-hidden [mask-image:linear-gradient(to_right,transparent,black_12px,black_calc(100%-12px),transparent)]"
                    >
                      <span
                        className={clsx(
                          'inline-block whitespace-nowrap pl-[100%] text-[12px] leading-5',
                          'animate-banner-marquee group-hover:[animation-play-state:paused]',
                          'motion-reduce:animate-none motion-reduce:pl-0 motion-reduce:block motion-reduce:truncate',
                          dark ? 'text-slate-300' : 'text-[rgba(0,0,0,0.65)]'
                        )}
                        style={{ animationDuration: `${marqueeSeconds(tickerText)}s` }}
                      >
                        {tickerText}
                      </span>
                    </span>
                  </Button>
                  <Tooltip
                    placement="bottom"
                    offset={6}
                    className="z-[200] max-w-[min(32rem,90vw)] max-h-[60vh] overflow-hidden px-3 py-2.5 bg-gray-900 text-white text-xs leading-relaxed rounded-lg shadow-xl whitespace-pre-wrap break-words"
                  >
                    <OverlayArrow>
                      <svg width={8} height={8} viewBox="0 0 8 8" className="fill-gray-900 rotate-180">
                        <path d="M0 0 L4 4 L8 0" />
                      </svg>
                    </OverlayArrow>
                    {b.body}
                  </Tooltip>
                </TooltipTrigger>
                <button
                  type="button"
                  onClick={() => dismiss(b.id)}
                  aria-label={`Dismiss ${b.heading}`}
                  title="Dismiss"
                  className={clsx(
                    'p-1 rounded-md flex-shrink-0 transition-colors',
                    dark ? 'text-slate-400 hover:text-slate-100 hover:bg-slate-800' : 'text-blue-700/60 hover:text-blue-900 hover:bg-blue-100'
                  )}
                >
                  <Icon icon="mdi:close" width={14} />
                </button>
              </div>
            </motion.div>
          );
        })}
      </AnimatePresence>
    </div>
  );
};

export default DashboardAnnouncementBanner;
