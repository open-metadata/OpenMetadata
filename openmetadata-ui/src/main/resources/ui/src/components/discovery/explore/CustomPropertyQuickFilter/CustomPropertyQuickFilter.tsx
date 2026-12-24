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
  Box,
  DropdownStagedFooter,
  Popover,
  PopoverTrigger,
  TriggerButton,
} from '@openmetadata/ui-core-components';
import type { Config, JsonTree } from '@react-awesome-query-builder/ui';
import { ComponentProps, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReferenceFields } from '../../../../enums/AdvancedSearch.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { QUERY_BUILDER_SURFACE } from '../../../../utils/queryBuilder/types';
import QueryBuilder from '../../../common/QueryBuilder/QueryBuilder';
import { CUSTOM_PROPERTY_FILTER_BUTTON_PRESET } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.constants';
import type { QueryBuilderNode } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.types';
import { countRules } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.utils';
import { useAdvanceSearch } from '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import {
  countFilterConditions,
  hasCustomPropertyFields,
} from './CustomPropertyQuickFilter.utils';

export interface CustomPropertyQuickFilterProps {
  /** The applied filter: the serialised Elasticsearch query, or '' for none. */
  value: string;
  onApply: (value: string) => void;
  /** Set when the surrounding provider offers one entity type's properties only. */
  entityType?: EntityType;
  /** Pass both to open the popover from elsewhere, e.g. the applied filter's edit button. */
  isOpen?: boolean;
  onOpenChange?: (isOpen: boolean) => void;
  /** A trigger at the right edge of its container opens `bottom end`, so the popover grows inward. */
  placement?: ComponentProps<typeof Popover>['placement'];
}

const CustomPropertyQuickFilter = ({
  value: appliedValue,
  onApply,
  entityType = EntityType.ALL,
  isOpen: controlledIsOpen,
  onOpenChange,
  placement = 'bottom start',
}: CustomPropertyQuickFilterProps) => {
  const { t } = useTranslation();
  const { config } = useAdvanceSearch();
  const [localIsOpen, setLocalIsOpen] = useState(false);
  const isOpen = controlledIsOpen ?? localIsOpen;
  const setIsOpen = onOpenChange ?? setLocalIsOpen;
  const [draft, setDraft] = useState({ value: '', count: 0, isValid: true });

  const extensionField = config.fields[EntityReferenceFields.EXTENSION];
  const fields = useMemo(
    () =>
      (extensionField
        ? { [EntityReferenceFields.EXTENSION]: extensionField }
        : {}) as Config['fields'],
    [extensionField]
  );
  const hasProperties = hasCustomPropertyFields(config);
  const appliedCount = useMemo(
    () => countFilterConditions(appliedValue, fields),
    [appliedValue, fields]
  );

  const applyFilter = (value: string) => {
    onApply(value);
    setIsOpen(false);
  };

  // Seeded on every open, including one requested from outside, so Apply without edits keeps the applied filter.
  const [seededFor, setSeededFor] = useState(false);
  if (isOpen !== seededFor) {
    setSeededFor(isOpen);
    if (isOpen) {
      setDraft({ value: appliedValue, count: appliedCount, isValid: true });
    }
  }

  const handleChange = (value: string, tree?: JsonTree) => {
    const count = countFilterConditions(value, fields);
    // An unfinished row is left out of the filter, so Applying would silently widen what the rows show.
    const isValid = count === countRules(tree as QueryBuilderNode | undefined);

    setDraft({ value, count, isValid });
  };

  const label = t('label.custom-property-plural');

  // An applied filter stays reachable even if the properties failed to load, so it can still be seen and cleared.
  if (!hasProperties && !appliedValue) {
    return null;
  }

  return (
    <PopoverTrigger isOpen={isOpen} onOpenChange={setIsOpen}>
      <TriggerButton
        hasSelection={Boolean(appliedValue)}
        isOpen={isOpen}
        label={label}
        testId={`search-dropdown-${EntityReferenceFields.EXTENSION}`}
        text={label}
        variant="button"
      />
      <Popover
        aria-label={label}
        className="tw:w-180 tw:max-w-[calc(100vw-2rem)]"
        placement={placement}>
        <Box
          className="tw:max-h-[60vh] tw:overflow-y-auto"
          data-testid="custom-property-quick-filter"
          direction="col">
          <QueryBuilder
            buttonPreset={CUSTOM_PROPERTY_FILTER_BUTTON_PRESET}
            entityType={entityType}
            fields={fields}
            rootField={EntityReferenceFields.EXTENSION}
            showCountPreview={false}
            surface={QUERY_BUILDER_SURFACE.BARE}
            value={appliedValue}
            onChange={handleChange}
          />
        </Box>
        <DropdownStagedFooter
          count={draft.count}
          isApplyDisabled={!draft.isValid}
          isClearDisabled={!appliedValue && !draft.value}
          onApply={() => applyFilter(draft.value)}
          onCancel={() => setIsOpen(false)}
          onClear={() => (appliedValue ? applyFilter('') : setIsOpen(false))}
        />
      </Popover>
    </PopoverTrigger>
  );
};

export default CustomPropertyQuickFilter;
