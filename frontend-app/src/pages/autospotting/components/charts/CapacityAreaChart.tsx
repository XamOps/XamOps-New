/**
 * Running capacity over time as two stacked areas: Spot at the bottom, On-Demand on top, so the top edge is the
 * total running and the green share is the Spot share. Plain SVG (no chart dependency). Long ranges are averaged
 * into at most MAX_POINTS columns. Hover, or Tab then the arrow keys, reads the exact IST time and values; the
 * svg also carries a text summary. With fewer than 3 readings it shows the latest numbers instead of a line.
 */
import React, { useMemo, useState } from 'react';
import { MUTED } from '../theme';
import { niceScale, tickLabel, tipLabel } from './TimeSeriesChart';
export interface CapacityPoint {
  at: string;
  spot: number;
  onDemand: number;
}
const W = 760;
const L = 34;
const R = 8;
const T = 8;
const B = 22;
const MAX_POINTS = 120;
const fmt = (v: number): string => String(Math.round(v * 10) / 10);
/** Average runs of consecutive points down to at most `max` points. */
export function downsample(points: CapacityPoint[], max: number = MAX_POINTS): CapacityPoint[] {
  if (points.length <= max) return points;
  const size = Math.ceil(points.length / max);
  const out: CapacityPoint[] = [];
  for (let i = 0; i < points.length; i += size) {
    const run = points.slice(i, i + size);
    out.push({
      at: run[0].at,
      spot: run.reduce((s, p) => s + p.spot, 0) / run.length,
      onDemand: run.reduce((s, p) => s + p.onDemand, 0) / run.length,
    });
  }
  return out;
}
const CapacityAreaChart: React.FC<{ points: CapacityPoint[]; ariaLabel: string; emptyText: string; height?: number }> = ({
  points: raw, ariaLabel, emptyText, height = 210,
}) => {
  const [hover, setHover] = useState<number | null>(null);
  const points = useMemo(() => downsample(raw), [raw]);
  const n = points.length;
  const empty = n === 0 || points.every(p => !(p.spot > 0) && !(p.onDemand > 0));
  if (empty) {
    return (
      <p role="status" className={`flex items-center justify-center rounded-lg bg-[rgba(0,0,0,0.02)] text-[12px] ${MUTED}`} style={{ height }}>
        {emptyText}
      </p>
    );
  }
  if (n < 3) {
    const last = points[n - 1];
    return (
      <div role="status" className="flex flex-col items-center justify-center gap-1 rounded-lg bg-[rgba(0,0,0,0.02)] text-center" style={{ height }}>
        <p className="text-[13px] font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">
          {`${fmt(last.spot)} on Spot, ${fmt(last.onDemand)} on On-Demand`}
        </p>
        <p className={`text-[12px] ${MUTED}`}>{`Latest reading, ${tipLabel(last.at)}. The trend shows once there is more history.`}</p>
      </div>
    );
  }
  const H = height;
  const plotW = W - L - R;
  const plotH = H - T - B;
  const { top, step } = niceScale(Math.max(...points.map(p => p.spot + p.onDemand)), true);
  const t0 = Date.parse(points[0].at);
  const t1 = Date.parse(points[n - 1].at);
  const span = t1 - t0;
  const x = (i: number): number => L + (span > 0 ? ((Date.parse(points[i].at) - t0) / span) * plotW : plotW / 2);
  const y = (v: number): number => T + plotH - (v / top) * plotH;
  const ticks: number[] = [];
  for (let v = 0; v <= top + 1e-9; v += step) ticks.push(v);
  const xTicks = [...new Set(Array.from({ length: 6 }, (_, k) => Math.round((k * (n - 1)) / 5)))];
  const area = (lo: (p: CapacityPoint) => number, hi: (p: CapacityPoint) => number): string =>
    `M${points.map((p, i) => `${x(i)},${y(hi(p))}`).join('L')}L${[...points].reverse().map((p, i) => `${x(n - 1 - i)},${y(lo(p))}`).join('L')}Z`;
  const top_ = (p: CapacityPoint) => p.spot + p.onDemand;
  const edge = (f: (p: CapacityPoint) => number): string => `M${points.map((p, i) => `${x(i)},${y(f(p))}`).join('L')}`;
  const peak = Math.max(...points.map(top_));
  const summary = `${ariaLabel}. ${n} points, ${tipLabel(points[0].at)} to ${tipLabel(points[n - 1].at)}. Spot peak ${fmt(Math.max(...points.map(p => p.spot)))}, On-Demand peak ${fmt(Math.max(...points.map(p => p.onDemand)))}, total peak ${fmt(peak)}.`;
  const move = (e: React.KeyboardEvent) => {
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      e.preventDefault();
      setHover(h => Math.min(n - 1, Math.max(0, (h ?? (e.key === 'ArrowRight' ? -1 : n)) + (e.key === 'ArrowRight' ? 1 : -1))));
    } else if (e.key === 'Escape') setHover(null);
  };
  const hp = hover === null ? null : points[hover];
  const gid = React.useId().replace(/:/g, '');
  return (
    <div className="relative">
      <div
        tabIndex={0}
        role="group"
        aria-label={`${ariaLabel}. Use the left and right arrow keys to read each point.`}
        onKeyDown={move}
        onBlur={() => setHover(null)}
        className="rounded-lg focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300"
      >
        <svg role="img" aria-label={summary} viewBox={`0 0 ${W} ${H}`} className="w-full" onMouseLeave={() => setHover(null)}>
          <defs>
            <linearGradient id={`${gid}s`} x1="0" x2="0" y1="0" y2="1" className="text-emerald-600">
              <stop offset="0" stopColor="currentColor" stopOpacity="0.55" />
              <stop offset="1" stopColor="currentColor" stopOpacity="0.12" />
            </linearGradient>
            <linearGradient id={`${gid}o`} x1="0" x2="0" y1="0" y2="1" className="text-indigo-600">
              <stop offset="0" stopColor="currentColor" stopOpacity="0.5" />
              <stop offset="1" stopColor="currentColor" stopOpacity="0.15" />
            </linearGradient>
          </defs>
          {ticks.map(v => (
            <g key={v}>
              <line x1={L} x2={W - R} y1={y(v)} y2={y(v)} stroke="rgba(0,0,0,0.07)" strokeDasharray={v === 0 ? undefined : '3 4'} />
              <text x={L - 6} y={y(v) + 3} textAnchor="end" fontSize={10} fill="rgba(0,0,0,0.6)">{v}</text>
            </g>
          ))}
          <path d={area(() => 0, p => p.spot)} fill={`url(#${gid}s)`} />
          <path d={area(p => p.spot, top_)} fill={`url(#${gid}o)`} />
          <path d={edge(p => p.spot)} fill="none" className="stroke-emerald-700" strokeWidth={1.75} strokeLinejoin="round" />
          <path d={edge(top_)} fill="none" className="stroke-indigo-700" strokeWidth={1.75} strokeLinejoin="round" />
          {xTicks.map(i => (
            <text key={i} x={x(i)} y={H - 6} textAnchor={i === 0 ? 'start' : i === n - 1 ? 'end' : 'middle'} fontSize={10} fill="rgba(0,0,0,0.6)">
              {tickLabel(points[i].at, span)}
            </text>
          ))}
          {hover !== null && (
            <g>
              <line x1={x(hover)} x2={x(hover)} y1={T} y2={y(0)} stroke="rgba(0,0,0,0.35)" />
              <circle cx={x(hover)} cy={y(points[hover].spot)} r={3.5} className="fill-emerald-700 stroke-white" strokeWidth={1.5} />
              <circle cx={x(hover)} cy={y(top_(points[hover]))} r={3.5} className="fill-indigo-700 stroke-white" strokeWidth={1.5} />
            </g>
          )}
          {points.map((p, i) => (
            <rect key={p.at} x={x(i) - plotW / n / 2} y={T} width={Math.max(2, plotW / n)} height={plotH} fill="transparent" onMouseEnter={() => setHover(i)}>
              <title>{`${tipLabel(p.at)}: Spot ${fmt(p.spot)}, On-Demand ${fmt(p.onDemand)}`}</title>
            </rect>
          ))}
        </svg>
      </div>
      {hp && hover !== null && (
        <div
          role="status"
          className="pointer-events-none absolute top-0 z-10 -translate-x-1/2 rounded-md border border-[rgba(0,0,0,0.12)] bg-white px-2.5 py-1.5 text-[11px] shadow-sm"
          style={{ left: `${Math.min(86, Math.max(14, (x(hover) / W) * 100))}%` }}
        >
          <p className="font-semibold text-[rgba(0,0,0,0.88)]">{tipLabel(hp.at)}</p>
          <p className="text-emerald-800">{`Spot: ${fmt(hp.spot)}`}</p>
          <p className="text-indigo-800">{`On-Demand: ${fmt(hp.onDemand)}`}</p>
          <p className={MUTED}>{`Spot share: ${Math.round((hp.spot / Math.max(1e-9, top_(hp))) * 100)}%`}</p>
        </div>
      )}
    </div>
  );
};
export default CapacityAreaChart;
