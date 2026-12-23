/**
 * Shared plain-SVG time-series chart for the Groups and Analytics graphs (no chart dependency). It draws an x
 * axis with IST tick labels, a y axis with gridlines, visible point markers (up to 60 points) and a
 * hover/focus tooltip with the exact time and values. `lines` draws one step line per series (running counts
 * that hold until the next bucket); `bars` draws grouped bars (counts per day, money per day). An all-zero
 * series shows the empty text instead of an empty frame.
 */
import React, { useState } from 'react';
import { MUTED } from '../theme';

export interface ChartSeries {
  label: string;
  /** Tailwind stroke class for lines, e.g. `stroke-emerald-600`. */
  line: string;
  /** Tailwind fill class for markers and bars, e.g. `fill-emerald-500`. */
  fill: string;
}
/** `at` is a UTC instant (ISO) or a UTC day (`YYYY-MM-DD`); `values` has one entry per series. */
export interface ChartPoint {
  at: string;
  values: number[];
}
interface Props {
  variant: 'lines' | 'bars';
  series: ChartSeries[];
  points: ChartPoint[];
  ariaLabel: string;
  emptyText: string;
  /** Format a y tick and a tooltip value; the default is a plain number. */
  formatValue?: (v: number) => string;
  /** Shared y maximum (per-group small multiples). */
  yMax?: number;
  /** Ticks are whole numbers (counts). Default true. */
  integerTicks?: boolean;
  height?: number;
}

const W = 600;
const L = 58;
const R = 12;
const T = 10;
const B = 26;
const DAY_MS = 86_400_000;
const MAX_MARKERS = 120;

const HM = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Kolkata', hour: '2-digit', minute: '2-digit', hour12: false });
const DM = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short' });
const DM_UTC = new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', day: '2-digit', month: 'short' });

const isDay = (at: string): boolean => !at.includes('T');
const ms = (at: string): number => Date.parse(isDay(at) ? `${at}T00:00:00Z` : at);

/** Axis label: hour of day (IST) for a span up to 2 days, `DD Mon` beyond; a UTC day is always `DD Mon`. */
export function tickLabel(at: string, spanMs: number): string {
  if (isDay(at)) return DM_UTC.format(ms(at));
  return spanMs <= 2 * DAY_MS ? HM.format(new Date(at)) : DM.format(new Date(at));
}
/** Exact time for the tooltip, in IST. */
export function tipLabel(at: string): string {
  if (isDay(at)) return `${DM_UTC.format(ms(at))} (UTC day)`;
  const d = new Date(at);
  return `${DM.format(d)} ${HM.format(d)} IST`;
}

/** A tidy y maximum and step (1, 2, 5 times a power of ten); counts never get a fractional step. */
export function niceScale(max: number, integer: boolean): { top: number; step: number } {
  const safe = max > 0 ? max : 1;
  const raw = safe / 4;
  const mag = Math.pow(10, Math.floor(Math.log10(raw)));
  const norm = raw / mag;
  let step = (norm <= 1 ? 1 : norm <= 2 ? 2 : norm <= 5 ? 5 : 10) * mag;
  if (integer) step = Math.max(1, Math.ceil(step));
  const top = Math.ceil(safe / step - 1e-9) * step;
  return { top, step };
}

const TimeSeriesChart: React.FC<Props> = ({
  variant, series, points, ariaLabel, emptyText, formatValue, yMax, integerTicks = true, height = 180,
}) => {
  const [hover, setHover] = useState<number | null>(null);
  const fmt = formatValue ?? ((v: number) => String(Math.round(v * 100) / 100));
  const allZero = points.length === 0 || points.every(p => p.values.every(v => !(v > 0)));
  if (allZero) {
    return (
      <p role="status" className={`flex items-center justify-center rounded-lg bg-[rgba(0,0,0,0.02)] text-[12px] ${MUTED}`} style={{ height }}>
        {emptyText}
      </p>
    );
  }
  const H = height;
  const plotW = W - L - R;
  const plotH = H - T - B;
  const dataMax = Math.max(...points.flatMap(p => p.values), 0);
  const { top, step } = niceScale(Math.max(dataMax, yMax ?? 0), integerTicks);
  const y = (v: number) => T + plotH - (v / top) * plotH;
  const n = points.length;
  const t0 = ms(points[0].at);
  const t1 = ms(points[n - 1].at);
  const span = t1 - t0;
  const bars = variant === 'bars';
  const slot = plotW / n;
  const x = (i: number): number => {
    if (bars) return L + slot * i + slot / 2;
    if (n === 1 || span <= 0) return L + plotW / 2;
    return L + ((ms(points[i].at) - t0) / span) * plotW;
  };
  const ticks: number[] = [];
  for (let v = 0; v <= top + 1e-9; v += step) ticks.push(v);
  const xTickCount = Math.min(n, 6);
  const xTicks = [...new Set(Array.from({ length: xTickCount }, (_, k) => (xTickCount === 1 ? 0 : Math.round((k * (n - 1)) / (xTickCount - 1)))))];
  const showMarkers = n <= MAX_MARKERS;
  const showLabels = bars && n <= 12;
  const summary = `${ariaLabel}. ${n} ${n === 1 ? 'point' : 'points'}, ${tipLabel(points[0].at)}${n > 1 ? ` to ${tipLabel(points[n - 1].at)}` : ''}. ${series
    .map((s, k) => `${s.label} peak ${fmt(Math.max(...points.map(p => p.values[k] ?? 0)))}`)
    .join(', ')}.`;
  const barW = Math.max(2, Math.min(28, (slot * 0.7) / series.length));
  const linePath = (k: number): string => {
    let d = '';
    points.forEach((p, i) => {
      const px = x(i);
      const py = y(p.values[k] ?? 0);
      d += i === 0 ? `M${px},${py}` : `H${px}V${py}`;
    });
    if (n > 1) d += `H${L + plotW}`;
    return d;
  };
  const hp = hover === null ? null : points[hover];
  return (
    <div className="relative">
      <svg role="img" aria-label={summary} viewBox={`0 0 ${W} ${H}`} className="w-full" onMouseLeave={() => setHover(null)}>
        {ticks.map(v => (
          <g key={v}>
            <line x1={L} x2={W - R} y1={y(v)} y2={y(v)} className="stroke-[rgba(0,0,0,0.08)]" strokeWidth={1} />
            <text x={L - 6} y={y(v) + 3} textAnchor="end" fontSize={10} className="fill-[rgba(0,0,0,0.55)]">
              {fmt(v)}
            </text>
          </g>
        ))}
        <line x1={L} x2={W - R} y1={y(0)} y2={y(0)} className="stroke-[rgba(0,0,0,0.3)]" strokeWidth={1} />
        {xTicks.map(i => (
          <text key={i} x={x(i)} y={H - 8} textAnchor="middle" fontSize={10} className="fill-[rgba(0,0,0,0.55)]">
            {tickLabel(points[i].at, span)}
          </text>
        ))}
        {!isDay(points[0].at) && (
          <text x={W - R} y={H - 8} textAnchor="end" fontSize={9} className="fill-[rgba(0,0,0,0.45)]">
            IST
          </text>
        )}
        {bars
          ? points.map((p, i) =>
              series.map((s, k) => {
                const v = p.values[k] ?? 0;
                const h = v > 0 ? Math.max(2, y(0) - y(v)) : 0;
                const bx = x(i) - (barW * series.length) / 2 + k * barW;
                return (
                  <g key={`${p.at}-${k}`}>
                    <rect x={bx} y={y(0) - h} width={barW - 1} height={h} rx={1.5} className={s.fill} fillOpacity={0.85} />
                    {showLabels && v > 0 && (
                      <text x={bx + (barW - 1) / 2} y={y(0) - h - 3} textAnchor="middle" fontSize={9} className="fill-[rgba(0,0,0,0.65)]">
                        {fmt(v)}
                      </text>
                    )}
                  </g>
                );
              }),
            )
          : series.map((s, k) => (
              <path key={s.label} d={linePath(k)} fill="none" strokeWidth={2} strokeLinejoin="round" className={s.line}>
                <title>{s.label}</title>
              </path>
            ))}
        {!bars &&
          showMarkers &&
          series.map((s, k) =>
            points.map((p, i) => <circle key={`${s.label}-${p.at}`} cx={x(i)} cy={y(p.values[k] ?? 0)} r={n > 40 ? 2 : 3} className={`${s.fill} stroke-white`} strokeWidth={1} data-testid="chart-point" />),
          )}
        {points.map((p, i) => (
          <rect
            key={p.at}
            x={bars ? L + slot * i : x(i) - Math.max(4, plotW / n / 2)}
            y={T}
            width={bars ? slot : Math.max(8, plotW / n)}
            height={plotH}
            fill="transparent"
            tabIndex={0}
            onMouseEnter={() => setHover(i)}
            onFocus={() => setHover(i)}
            onBlur={() => setHover(null)}
          >
            <title>{`${tipLabel(p.at)}: ${series.map((s, k) => `${s.label} ${fmt(p.values[k] ?? 0)}`).join(', ')}`}</title>
          </rect>
        ))}
        {hover !== null && <line x1={x(hover)} x2={x(hover)} y1={T} y2={y(0)} className="stroke-indigo-300" strokeWidth={1} />}
      </svg>
      {hp && hover !== null && (
        <div
          role="tooltip"
          className="pointer-events-none absolute top-0 z-10 -translate-x-1/2 rounded-md border border-[rgba(0,0,0,0.12)] bg-white px-2 py-1 text-[11px] shadow-sm"
          style={{ left: `${Math.min(88, Math.max(12, (x(hover) / W) * 100))}%` }}
        >
          <p className="font-semibold">{tipLabel(hp.at)}</p>
          {series.map((s, k) => (
            <p key={s.label}>{`${s.label}: ${fmt(hp.values[k] ?? 0)}`}</p>
          ))}
        </div>
      )}
    </div>
  );
};
export default TimeSeriesChart;
