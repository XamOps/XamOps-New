/** The card, ink and muted classes the SRE incident pages use, so knowledge panels match them. */
export const knowledgeClasses = (dark: boolean) => ({
  card: dark ? 'bg-[#0b1220] border-[rgba(255,255,255,0.1)]' : 'bg-white border-[rgba(0,0,0,0.12)]',
  ink: dark ? 'text-[rgba(255,255,255,0.9)]' : 'text-[rgba(0,0,0,0.88)]',
  muted: dark ? 'text-[rgba(255,255,255,0.55)]' : 'text-[rgba(0,0,0,0.5)]',
  rule: dark ? 'border-[rgba(255,255,255,0.08)]' : 'border-[rgba(0,0,0,0.08)]',
  error: dark ? 'text-red-300' : 'text-red-700',
  field: dark
    ? 'bg-[#0b1220] border-[rgba(255,255,255,0.15)] text-[rgba(255,255,255,0.9)]'
    : 'bg-white border-[rgba(0,0,0,0.15)] text-[rgba(0,0,0,0.88)]',
});
