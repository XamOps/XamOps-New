import React from 'react';
import { GLOSSARY } from './plainWords';
import { CARD, MUTED } from './theme';
/** The Glossary panel: each term in plain words. Static copy. */
const Glossary: React.FC = () => (
  <section id="as-glossary" aria-label="Glossary" className={`${CARD} mb-4 p-5`}>
    <h2 className="text-[13px] font-semibold text-neutral-900">Glossary</h2>
    <dl className="mt-3 grid gap-x-8 gap-y-3 md:grid-cols-2">
      {GLOSSARY.map(g => (
        <div key={g.term}>
          <dt className="text-[13px] font-semibold text-neutral-900">{g.term}</dt>
          <dd className={`text-[13px] ${MUTED}`}>{g.text}</dd>
        </div>
      ))}
    </dl>
  </section>
);
export default Glossary;
