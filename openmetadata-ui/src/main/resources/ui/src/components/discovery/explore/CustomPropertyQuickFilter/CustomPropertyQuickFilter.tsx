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
import { isEmpty, isString } from 'lodash';
import Qs from 'qs';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { EntityReferenceFields } from '../../../../enums/AdvancedSearch.enum';
import { EntityType } from '../../../../enums/entity.enum';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { QUERY_BUILDER_SURFACE } from '../../../../utils/queryBuilder/types';
import QueryBuilder from '../../../common/QueryBuilder/QueryBuilder';
import { CUSTOM_PROPERTY_FILTER_BUTTON_PRESET } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.constants';
import type { QueryBuilderNode } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.types';
import { countRules } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.utils';
import { useAdvanceSearch } from '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import { countFilterConditions } from './CustomPropertyQuickFilter.utils';

const CustomPropertyQuickFilter = () => {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const navigate = useNavigate();
  const { config } = useAdvanceSearch();
  const [isOpen, setIsOpen] = useState(false);
  const [draft, setDraft] = useState({ value: '', count: 0, isValid: true });

  const parsedSearch = useMemo(
    () => Qs.parse(location.search, { ignoreQueryPrefix: true }),
    [location.search]
  );
  const appliedValue = isString(parsedSearch.customPropertyFilter)
    ? parsedSearch.customPropertyFilter
    : '';

  const extensionField = config.fields[EntityReferenceFields.EXTENSION];
  const fields = useMemo(
    () =>
      (extensionField
        ? { [EntityReferenceFields.EXTENSION]: extensionField }
        : {}) as Config['fields'],
    [extensionField]
  );
  const hasProperties = !isEmpty(
    (extensionField as { subfields?: unknown } | undefined)?.subfields
  );
  const appliedCount = useMemo(
    () => countFilterConditions(appliedValue, fields),
    [appliedValue, fields]
  );

  const applyFilter = (value: string) => {
    navigate({
      pathname: location.pathname,
      search: Qs.stringify({
        ...parsedSearch,
        currentPage: '1',
        customPropertyFilter: value || undefined,
      }),
    });
    setIsOpen(false);
  };

  const handleOpenChange = (open: boolean) => {
    if (open) {
      setDraft({ value: appliedValue, count: appliedCount, isValid: true });
    }
    setIsOpen(open);
  };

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
    <PopoverTrigger isOpen={isOpen} onOpenChange={handleOpenChange}>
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
        placement="bottom start">
        <Box
          className="tw:max-h-[60vh] tw:overflow-y-auto"
          data-testid="custom-property-quick-filter"
          direction="col">
          <QueryBuilder
            buttonPreset={CUSTOM_PROPERTY_FILTER_BUTTON_PRESET}
            entityType={EntityType.ALL}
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
