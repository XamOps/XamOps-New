import React from 'react';
import type { TypeChoice } from '../../../api/autospottingApi';
import { NOT_PRICED } from '../../../utils/formatMoney';
import { BTN_SECONDARY, CHECKBOX, MUTED, Notice, TABLE, TD_SM, TH_SM, THEAD_ROW, TR } from './theme';

/** Fewer kept types than this lowers Spot availability; the plan then asks for an acknowledgment. */
export const FEW_TYPES_HINT_BELOW = 3;
export const FEW_TYPES_HINT =
  'Fewer than 3 instance types lowers the chance of getting Spot capacity. The plan will ask you to acknowledge this.';
export const ATTRIBUTE_BASED_NOTE =
  "AWS chooses instance types for this group from its attribute requirements, so you can't pick individual types here.";
export const NO_INTERRUPTION_DATA = 'Interruption frequency is not shown: AWS does not publish it through an API XamOps can read.';

/** Choices from the plan, or bare rows for a list of type names (an older plan without facts). */
export function choicesFrom(choices: TypeChoice[] | undefined, offered: string[], originalType?: string | null): TypeChoice[] {
  if (choices && choices.length > 0) return choices;
  return offered.map(type => ({
    type,
    vcpu: null,
    memoryMib: null,
    architecture: null,
    burstable: null,
    spotPerHour: null,
    onDemandPerHour: null,
    selected: true,
    current: false,
    original: type === originalType,
  }));
}

/** The plan's own selection, original first. */
export const selectedFrom = (choices: TypeChoice[]): string[] => choices.filter(c => c.selected).map(c => c.type);

/** Same set of types, order aside. */
export const sameTypes = (a: string[] | null | undefined, b: string[] | null | undefined): boolean =>
  !!a && !!b && a.length === b.length && a.every(t => b.includes(t));

const price = (v: number | null) => (v === null || v === undefined ? NOT_PRICED : `USD ${v.toFixed(4)}/h`);
const memory = (mib: number | null) => (mib === null || mib === undefined ? '--' : `${Math.round((mib / 1024) * 10) / 10} GiB`);
function saving(c: TypeChoice): string {
  if (c.spotPerHour === null || c.onDemandPerHour === null || !c.onDemandPerHour) return '--';
  return `${Math.round((1 - c.spotPerHour / c.onDemandPerHour) * 100)}%`;
}

interface Props {
  choices: TypeChoice[];
  selected: string[];
  onChange: (types: string[]) => void;
  originalType: string | null | undefined;
  disabled?: boolean;
  /** Shown when given: go back to the type selector's own list. */
  onReset?: () => void;
  caption?: string;
  /** AWS chooses the types (attribute requirements): the list is shown read-only with the note. */
  attributeBased?: boolean;
}

/**
 * The instance types a plan uses (any AWS profile): every type the type selector accepts for this group, with
 * vCPU, memory, architecture, Spot and On-Demand price. The group's own type stays and cannot be removed.
 * The server checks the list again when the plan is made.
 */
export const InstanceTypePicker: React.FC<Props> = ({ choices, selected, onChange, originalType, disabled: disabledProp, onReset: onResetProp, caption = 'Instance types', attributeBased }) => {
  const disabled = disabledProp || attributeBased;
  const onReset = attributeBased ? undefined : onResetProp;
  const toggle = (t: string) => {
    if (t === originalType) return;
    onChange(selected.includes(t) ? selected.filter(x => x !== t) : [...selected, t]);
  };
  return (
    <div>
      <div className="overflow-x-auto rounded-xl border border-[rgba(0,0,0,0.12)]">
        <table className={TABLE}>
          <caption className="sr-only">{caption}</caption>
          <thead>
            <tr className={THEAD_ROW}>
              <th scope="col" className={TH_SM}>
                <span className="sr-only">Use</span>
              </th>
              <th scope="col" className={TH_SM}>Type</th>
              <th scope="col" className={TH_SM}>vCPU</th>
              <th scope="col" className={TH_SM}>Memory</th>
              <th scope="col" className={TH_SM}>Architecture</th>
              <th scope="col" className={TH_SM}>Spot</th>
              <th scope="col" className={TH_SM}>On-Demand</th>
              <th scope="col" className={TH_SM}>Saving</th>
            </tr>
          </thead>
          <tbody>
            {choices.map(c => {
              const isOriginal = c.type === originalType || c.original;
              const id = `as-type-${c.type.replace(/[^a-z0-9]/gi, '-')}`;
              return (
                <tr key={c.type} className={TR}>
                  <td className={TD_SM}>
                    <input
                      id={id}
                      type="checkbox"
                      checked={selected.includes(c.type)}
                      disabled={disabled || isOriginal}
                      onChange={() => toggle(c.type)}
                      className={CHECKBOX}
                    />
                  </td>
                  <td className={`${TD_SM} font-medium`}>
                    <label htmlFor={id} className="cursor-pointer">
                      {c.type}
                      {isOriginal && ' '}
                      {isOriginal && <span className={`block text-[11px] font-normal ${MUTED}`}>current, stays On-Demand</span>}
                      {!isOriginal && c.current && ' '}
                      {!isOriginal && c.current && <span className={`block text-[11px] font-normal ${MUTED}`}>in use now</span>}
                    </label>
                  </td>
                  <td className={TD_SM}>{c.vcpu ?? '--'}</td>
                  <td className={TD_SM}>{memory(c.memoryMib)}</td>
                  <td className={TD_SM}>{c.architecture ?? '--'}</td>
                  <td className={TD_SM}>{price(c.spotPerHour)}</td>
                  <td className={TD_SM}>{price(c.onDemandPerHour)}</td>
                  <td className={TD_SM}>{saving(c)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <div className="mt-2 flex flex-wrap items-center gap-3">
        <p className={`text-[12px] ${MUTED}`}>{`${selected.length} of ${choices.length} types selected`}</p>
        {onReset && (
          <button type="button" onClick={onReset} disabled={disabled} className={BTN_SECONDARY}>
            Reset to recommended
          </button>
        )}
      </div>
      {attributeBased && (
        <Notice tone="info" className="mt-2">
          {ATTRIBUTE_BASED_NOTE}
        </Notice>
      )}
      {!attributeBased && selected.length < FEW_TYPES_HINT_BELOW && (
        <Notice tone="warning" className="mt-2">
          {FEW_TYPES_HINT}
        </Notice>
      )}
      <p className={`mt-2 text-[11px] ${MUTED}`}>{NO_INTERRUPTION_DATA}</p>
    </div>
  );
};

export default InstanceTypePicker;
