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

import { useTranslation } from 'react-i18next';
import { EntityFields } from '../../../../enums/AdvancedSearch.enum';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';

const FIELD_NAMES: Partial<Record<string, string>> = {
  [EntityFields.DATA_PRODUCT]: 'label.data-product-lowercase',
  [EntityFields.DOMAINS]: 'label.domain-lowercase',
  [EntityFields.OWNERS]: 'label.owner-lowercase',
  [EntityFields.TAG]: 'label.tag-lowercase',
  [EntityFields.TIER]: 'label.tier-lowercase',
};

export interface NarrowingField {
  id: string;
  label: string;
  /** The filters once every value of this field is taken away. */
  without: ExploreQuickFilterField[];
}

/**
 * The quick filters that are set, by field: a list shows what has any of a field's values, so
 * taking away one of them never shows more.
 */
export const useNarrowingFields = (
  quickFilters: ExploreQuickFilterField[]
): NarrowingField[] => {
  const { t } = useTranslation();

  return quickFilters
    .filter(({ value }) => value?.length)
    .map(({ key, label, value = [] }) => ({
      id: key,
      label: `${t(FIELD_NAMES[key] ?? label)}: ${value
        .map((option) => option.label)
        .join(', ')}`,
      without: quickFilters.map((field) =>
        field.key === key ? { ...field, value: [] } : field
      ),
    }));
};
