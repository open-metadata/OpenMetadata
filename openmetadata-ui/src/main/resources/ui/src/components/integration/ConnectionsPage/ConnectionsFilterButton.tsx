/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import {
  Button,
  CheckboxBase,
  Dropdown,
  Input,
  Tooltip,
} from '@openmetadata/ui-core-components';
import {
  Check,
  ChevronDown,
  Search,
} from '@openmetadata/ui-core-components/icons';
import React, { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';

/** Id for the disabled empty-state row. Prefixed so it cannot collide with a real option value. */
const NO_RESULTS_KEY = '__connections_filter_button_no_results__';

export interface ConnectionsFilterButtonOption {
  value: string;
  label: string;
  /** Optional trailing text (e.g. a count) rendered after the label. */
  supportingText?: string;
}

interface ConnectionsFilterButtonBaseProps {
  /**
   * Trigger fallback label when nothing is selected. Optional — a call site
   * that always has a value (e.g. a single-select filter with a persisted
   * default) can omit it, in which case the trigger renders empty in the
   * zero-selected state.
   */
  label?: string;
  options: ConnectionsFilterButtonOption[];
  iconLeading?: React.FC<{ className?: string }>;
  /** Optional per-item leading node (e.g. a colored swatch/icon) rendered before the label. */
  renderItemIcon?: (optionValue: string) => React.ReactNode;
  testId?: string;
  /** Show a search box above the list. Worth it once the list outgrows a glance. */
  searchable?: boolean;
  /** Custom label for the empty-state row, rendered as "No <emptyLabel>". Falls back to "No options". */
  emptyLabel?: string;
  /** Lets a caller load its options only once the menu opens. */
  onOpenChange?: (isOpen: boolean) => void;
  /** Shows a loading row instead of the empty-state row while options are fetched. */
  isLoading?: boolean;
}

interface SingleConnectionsFilterButtonProps
  extends ConnectionsFilterButtonBaseProps {
  multiple?: false;
  value: string;
  onChange: (value: string) => void;
}

interface MultiConnectionsFilterButtonProps
  extends ConnectionsFilterButtonBaseProps {
  multiple: true;
  /** Empty means "no filter", not "match nothing" — the trigger falls back to `label`. */
  value: string[];
  onChange: (value: string[]) => void;
}

/**
 * A discriminated union rather than a widened `string | string[]`, so single-select call sites keep
 * their existing prop types and cannot be handed an array by mistake.
 */
export type ConnectionsFilterButtonProps =
  | SingleConnectionsFilterButtonProps
  | MultiConnectionsFilterButtonProps;

/**
 * Filter dropdown for the Connections page: trigger button showing the active selection, with a
 * popover list whose selected item is indicated by a light-brand background, blue label text, and
 * a checkmark.
 *
 * Multi-select is opt-in via `multiple`. `Dropdown.Menu` applies its
 * `selectionMode`/`disallowEmptySelection` defaults before spreading props, so both are overridable
 * from here without touching the core component.
 */
const getOptionTextClass = (state: {
  isDisabled: boolean;
  isSelected: boolean;
}): string => {
  if (state.isDisabled) {
    return 'tw:text-disabled';
  }

  if (state.isSelected) {
    return 'tw:text-brand-secondary';
  }

  return 'tw:text-secondary';
};

// One trigger drives search, single/multi-select, an optional "all" row and per-option icons, so the
// branching reflects those independent features rather than one convoluted decision.
/* eslint-disable sonarjs/cyclomatic-complexity */
export const ConnectionsFilterButton: React.FC<ConnectionsFilterButtonProps> = (
  props
) => {
  /* eslint-enable sonarjs/cyclomatic-complexity */
  const {
    label,
    options,
    iconLeading,
    renderItemIcon,
    testId,
    searchable,
    emptyLabel,
    onOpenChange,
    isLoading,
  } = props;
  const { t } = useTranslation();
  const [query, setQuery] = useState('');

  const selectedValues = props.multiple ? props.value : [props.value];
  const labelOf = (optionValue: string) =>
    options.find((option) => option.value === optionValue)?.label;

  // One selection reads better as the thing selected; several only fit as a count, so the
  // trigger carries a tooltip naming them — otherwise "3 selected" is unreadable without
  // reopening the menu.
  const selectedLabels = selectedValues.map((value) => labelOf(value) ?? value);

  let triggerLabel = label;
  if (selectedValues.length === 1) {
    triggerLabel = selectedLabels[0];
  } else if (selectedValues.length > 1) {
    triggerLabel = t('label.n-selected', { count: selectedValues.length });
  }
  const triggerTitle =
    selectedLabels.length > 1 ? selectedLabels.join(', ') : undefined;

  const visibleOptions = useMemo(() => {
    const needle = query.trim().toLowerCase();
    const matching = needle
      ? options.filter((option) => option.label.toLowerCase().includes(needle))
      : options;

    // Selected first, so a selection stays visible without scrolling to find it. Stable within
    // each group, so the underlying order (alphabetical) still holds.
    const selected = new Set(selectedValues);

    return [
      ...matching.filter((option) => selected.has(option.value)),
      ...matching.filter((option) => !selected.has(option.value)),
    ];
  }, [options, query, selectedValues.join(',')]);

  const handleSelectionChange = (keys: 'all' | Iterable<React.Key>) => {
    // react-aria signals select-all with the literal string 'all', which satisfies
    // Iterable<React.Key> — Array.from would silently split it into ['a','l','l'] and write three
    // bogus values to the caller.
    const next =
      keys === 'all'
        ? options.map((option) => option.value)
        : Array.from(keys).map(String);
    if (props.multiple) {
      props.onChange(next);
    } else if (next[0] !== undefined) {
      props.onChange(next[0]);
    }
  };

  let emptyRowLabel = t('label.no-options');
  if (isLoading) {
    emptyRowLabel = t('label.loading');
  } else if (emptyLabel) {
    emptyRowLabel = t('label.no-entity', { entity: emptyLabel });
  }

  const trigger = (
    <Button
      color="secondary"
      data-testid={testId}
      iconLeading={iconLeading}
      iconTrailing={ChevronDown}>
      {triggerLabel}
    </Button>
  );

  return (
    // Reopening should start from the full list, not from whatever was typed last time — a stale
    // query reads as "this filter has no options".
    <Dropdown.Root
      onOpenChange={(isOpen) => {
        if (!isOpen) {
          setQuery('');
        }
        onOpenChange?.(isOpen);
      }}>
      {/* The trigger collapses to "N selected" once there is more than one, so the tooltip is the
          only way to see which. It wraps the button rather than the whole Dropdown.Root so the menu
          stays the trigger's sibling. */}
      {triggerTitle ? (
        <Tooltip placement="top" title={triggerTitle}>
          {trigger}
        </Tooltip>
      ) : (
        trigger
      )}
      <Dropdown.Popover
        // A search box needs room to be usable; without one the popover should still hug its
        // options rather than reserving that width.
        className={searchable ? 'tw:w-64' : 'tw:min-w-36'}
        placement="bottom left">
        {searchable && (
          <div className="tw:p-2">
            <Input
              autoComplete="off"
              data-testid={testId ? `${testId}-search` : undefined}
              icon={Search}
              placeholder={t('label.search')}
              size="sm"
              value={query}
              onChange={setQuery}
            />
          </div>
        )}
        <Dropdown.Menu
          // The base Dropdown moved scroll to consumers, so without this a long list runs off
          // screen instead of scrolling.
          className="tw:max-h-64 tw:overflow-y-auto"
          disallowEmptySelection={!props.multiple}
          selectedKeys={selectedValues}
          selectionMode={props.multiple ? 'multiple' : 'single'}
          onSelectionChange={handleSelectionChange}>
          {/* Without this a search that matches nothing renders an empty popover, which is
              indistinguishable from the menu failing to load. */}
          {visibleOptions.length === 0 ? (
            <Dropdown.Item isDisabled id={NO_RESULTS_KEY} key={NO_RESULTS_KEY}>
              {() => (
                <span className="tw:px-2.5 tw:py-2 tw:text-sm tw:text-tertiary">
                  {emptyRowLabel}
                </span>
              )}
            </Dropdown.Item>
          ) : (
            visibleOptions.map((opt) => (
              <Dropdown.Item id={opt.value} key={opt.value}>
                {(state) => (
                  <div className="tw:flex tw:w-full tw:items-center tw:justify-between tw:gap-2">
                    <div className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-2">
                      {props.multiple && (
                        <CheckboxBase isSelected={state.isSelected} size="sm" />
                      )}
                      {renderItemIcon?.(opt.value)}
                      <span
                        className={[
                          'tw:grow tw:truncate tw:text-sm',
                          getOptionTextClass(state),
                        ].join(' ')}>
                        {opt.label}
                      </span>
                      {opt.supportingText && (
                        <span className="tw:shrink-0 tw:text-xs tw:text-tertiary">
                          {opt.supportingText}
                        </span>
                      )}
                    </div>
                    {state.isSelected && !props.multiple && (
                      <Check
                        aria-hidden="true"
                        className="tw:size-4 tw:shrink-0 tw:text-brand-secondary"
                        height={16}
                        width={16}
                      />
                    )}
                  </div>
                )}
              </Dropdown.Item>
            ))
          )}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default ConnectionsFilterButton;
