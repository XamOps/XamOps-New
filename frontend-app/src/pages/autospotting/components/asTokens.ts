/**
 * The one file with raw hex colours: the values of the "Autospotting, crisp redesign" mockup (mockup-spec.md).
 * Class strings elsewhere use Tailwind's neutral/green/amber/blue/red scales, which hold the same values; this file is
 * for the places that need a literal colour (SVG and chart fills). Colour is only for state.
 */
export const PALETTE = {
  pageBg: '#F5F5F5',
  panel: '#FFFFFF',
  border: '#E5E5E5',
  rowDivider: '#F0F0F0',
  headerBg: '#FAFAFA',
  text: '#171717',
  textSecondary: '#525252',
  textMuted: '#737373',
  dotNeutral: '#A3A3A3',
  dotNotSupported: '#E5E5E5',
  primary: '#171717',
  primaryHover: '#404040',
  saving: '#16A34A',
  savingText: '#15803D',
  attention: '#D97706',
  attentionText: '#B45309',
  starting: '#2563EB',
  danger: '#B91C1C',
  onDemandBar: '#D4D4D4',
  youPaidBar: '#171717',
  fallbackShade: '#FFF7ED',
  fallbackLine: '#FDBA74',
} as const;
/** Mono text uses the system monospace stack; JetBrains Mono is not loaded by the app (no new font request). */
export const MONO = 'font-mono';
