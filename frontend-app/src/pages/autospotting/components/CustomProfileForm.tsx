import React from 'react';
import type { CustomSettings, TypeChoice } from '../../../api/autospottingApi';
import { BTN_SECONDARY, FIELD_LABEL, INPUT, MUTED, Notice } from './theme';
import InstanceTypePicker, { ATTRIBUTE_BASED_NOTE, choicesFrom, selectedFrom } from './InstanceTypePicker';

export const MIN_CUSTOM_TYPES = 2;

/** The form's values as typed: numbers stay text until validated. */
export interface CustomFormValues {
  base: string;
  percent: string;
  /** null until the customer changes the list: the plan's offered types are then all selected. */
  types: string[] | null;
}

export const DEFAULT_CUSTOM_FORM: CustomFormValues = { base: '1', percent: '50', types: null };

const isWhole = (s: string, min: number, max: number) => /^\d{1,4}$/.test(s) && Number(s) >= min && Number(s) <= max;

/** The settings sent with the plan request, or the first reason they cannot be sent. */
export function validateCustom(
  v: CustomFormValues,
  desired: number | null | undefined,
  offered: string[],
  originalType: string | null | undefined,
): { settings: CustomSettings | null; error: string | null } {
  if (!isWhole(v.base, 0, 1000)) return { settings: null, error: 'On-Demand base must be a whole number, 0 or more.' };
  if (!isWhole(v.percent, 0, 100)) return { settings: null, error: 'On-Demand percentage must be a whole number from 0 to 100.' };
  const base = Number(v.base);
  const percent = Number(v.percent);
  if (base === 0 && percent !== 0) {
    return { settings: null, error: 'Keep at least 1 On-Demand instance as the base. A base of 0 is only for 100% Spot, with percentage 0.' };
  }
  if (desired !== null && desired !== undefined && base >= desired) {
    return { settings: null, error: `At the current size of ${desired}, a base of ${base} would keep every instance On-Demand.` };
  }
  const chosen = v.types ?? offered;
  if (offered.length > 0) {
    if (chosen.length < MIN_CUSTOM_TYPES) return { settings: null, error: `Choose at least ${MIN_CUSTOM_TYPES} instance types.` };
    if (originalType && !chosen.includes(originalType)) {
      return { settings: null, error: `Keep ${originalType}, the group's current type. It stays the On-Demand type.` };
    }
  }
  return {
    settings: { onDemandBase: base, onDemandPercentageAboveBase: percent, instanceTypes: offered.length > 0 ? chosen : null },
    error: null,
  };
}

/** The list the Custom form starts from: the plan's own selection when it has type facts, else every offered type. */
export const defaultCustomTypes = (choices: TypeChoice[] | undefined, offered: string[]): string[] =>
  choices && choices.length > 0 ? selectedFrom(choices) : offered;

export const sameCustom = (a: CustomSettings | null, b: CustomSettings | null): boolean =>
  !!a && !!b &&
  a.onDemandBase === b.onDemandBase &&
  a.onDemandPercentageAboveBase === b.onDemandPercentageAboveBase &&
  JSON.stringify(a.instanceTypes ?? null) === JSON.stringify(b.instanceTypes ?? null);

interface Props {
  values: CustomFormValues;
  onChange: (v: CustomFormValues) => void;
  offeredTypes: string[];
  /** The plan's type facts and prices, when it has them. */
  typeChoices?: TypeChoice[];
  originalType: string | null | undefined;
  error: string | null;
  reviewed: boolean;
  busy: boolean;
  onReview: () => void;
  /** AWS chooses this group's types (attribute requirements): no picker, a note instead. */
  attributeBased?: boolean;
}

/** The Custom profile's settings (design-ux-ops.md 3.x): they are reviewed as a plan, never applied directly. */
export const CustomProfileForm: React.FC<Props> = ({ values, onChange, offeredTypes, typeChoices, originalType, error, reviewed, busy, onReview, attributeBased }) => {
  const chosen = values.types ?? defaultCustomTypes(typeChoices, offeredTypes);
  return (
    <div className="mt-3 rounded-xl border border-indigo-200 bg-indigo-50/40 p-3" aria-label="Custom profile settings" role="group">
      <div className="grid grid-cols-2 gap-3">
        <label className="block">
          <span className={`block ${FIELD_LABEL}`}>On-Demand base capacity</span>
          <input
            type="text"
            inputMode="numeric"
            value={values.base}
            onChange={e => onChange({ ...values, base: e.target.value.trim() })}
            className={`mt-1.5 w-full ${INPUT}`}
          />
        </label>
        <label className="block">
          <span className={`block ${FIELD_LABEL}`}>On-Demand % above base</span>
          <input
            type="text"
            inputMode="numeric"
            value={values.percent}
            onChange={e => onChange({ ...values, percent: e.target.value.trim() })}
            className={`mt-1.5 w-full ${INPUT}`}
          />
        </label>
      </div>
      <p className={`mt-2 text-[12px] ${MUTED}`}>
        The base is always On-Demand. Above it, this share stays On-Demand and the rest runs on Spot.
      </p>
      {attributeBased && (
        <Notice tone="info" className="mt-3">
          {ATTRIBUTE_BASED_NOTE}
        </Notice>
      )}
      {offeredTypes.length > 0 && (
        <fieldset className="mt-3">
          <legend className={FIELD_LABEL}>Instance types</legend>
          <div className="mt-1.5">
            <InstanceTypePicker
              choices={choicesFrom(typeChoices, offeredTypes, originalType)}
              selected={chosen}
              onChange={types => onChange({ ...values, types })}
              originalType={originalType}
              disabled={busy}
              caption="Custom profile instance types"
            />
          </div>
        </fieldset>
      )}
      {error && (
        <p role="alert" className="mt-3 text-[12px] font-medium text-red-700">
          {error}
        </p>
      )}
      <button type="button" onClick={onReview} disabled={busy || error !== null || reviewed} className={`mt-3 ${BTN_SECONDARY}`}>
        {reviewed ? 'Custom plan reviewed' : 'Review custom plan'}
      </button>
    </div>
  );
};
export default CustomProfileForm;
