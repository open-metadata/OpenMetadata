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

import { isEmpty } from 'lodash';
import { SearchDropdownOption } from '../SearchDropdown/SearchDropdown.interface';
import { ExploreQuickFilterField } from './ExplorePage.interface';

/**
 * Splits filters into those shown on the bar and those listed under
 * "More filters". A filter past the cap still sits on the bar while it has a
 * value or is the one just opened from the menu.
 */
export const splitOverflowFields = (
  fields: ExploreQuickFilterField[],
  maxVisible: number | undefined,
  openKey: string | null
): {
  primaryFields: ExploreQuickFilterField[];
  addedFields: ExploreQuickFilterField[];
  menuFields: ExploreQuickFilterField[];
} => {
  const cap = maxVisible ?? fields.length;
  const overflow = fields.slice(cap);
  const isOnBar = (field: ExploreQuickFilterField) =>
    !isEmpty(field.value) || field.key === openKey;

  return {
    primaryFields: fields.slice(0, cap),
    addedFields: overflow.filter(isOnBar),
    menuFields: overflow.filter((field) => !isOnBar(field)),
  };
};

/**
 * Focuses a filter's trigger inside the bar. The More filters menu returns
 * focus to its own trigger when it closes, so a filter opened from it would
 * otherwise leave focus behind on that trigger.
 */
export const focusFilterTrigger = (
  container: HTMLElement | null,
  fieldKey: string
) => {
  const testId = `search-dropdown-${fieldKey}`;
  Array.from(container?.querySelectorAll<HTMLElement>('[data-testid]') ?? [])
    .find((element) => element.dataset.testid === testId)
    ?.focus();
};

export const toFilterSelectOptions = (options: SearchDropdownOption[]) =>
  options.map((option) => ({
    value: option.key,
    label: option.label,
    textValue: option.label,
    count: option.count,
    icon: option.icon,
  }));

/** A field with its own options maps them; the rest share the bar's list. */
export const getFieldSelectOptions = (
  fieldOptions: SearchDropdownOption[] | undefined,
  sharedOptions: ReturnType<typeof toFilterSelectOptions>
) => (fieldOptions ? toFilterSelectOptions(fieldOptions) : sharedOptions);
