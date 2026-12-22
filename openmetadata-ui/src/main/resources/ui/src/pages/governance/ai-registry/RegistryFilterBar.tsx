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
  Badge,
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  FilterSelect,
} from '@openmetadata/ui-core-components';
import {
  Columns03,
  FilterLines,
  Grid01,
  List,
  SwitchVertical01,
} from '@openmetadata/ui-core-components/icons';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { AI_REGISTRY_ASSETS } from '../../../constants/aiRegistry.constants';
import {
  RegistryFilters,
  RegistrySort,
  RegistryView,
  singleFilterSelection,
} from './RegistryBrowse.utils';
import RegistryFacet from './RegistryFacet';
import {
  REGISTRY_FILTER_TRIGGER,
  REGISTRY_STATUS_LABELS,
} from './RegistryPresentation.constants';

interface RegistryFilterBarProps {
  filters: RegistryFilters;
  view: RegistryView;
  sort: RegistrySort;
  total?: number;
  filtered: boolean;
  // Classic mode has no page header, so its search and Add button sit here.
  leading?: ReactNode;
  onClear: () => void;
  onFilterChange: (
    key: keyof RegistryFilters | 'q' | 'view' | 'sort',
    value?: string
  ) => void;
}

export default function RegistryFilterBar({
  filters,
  view,
  sort,
  total,
  filtered,
  leading,
  onClear,
  onFilterChange,
}: RegistryFilterBarProps) {
  const { t } = useTranslation();
  const typeOptions = AI_REGISTRY_ASSETS.map((asset) => ({
    value: String(asset.entityType),
    label: t(asset.labelKey),
  }));
  const views = [
    { id: 'table', icon: List, label: t('label.table') },
    { id: 'cards', icon: Grid01, label: t('label.grid') },
    { id: 'board', icon: Columns03, label: t('label.status-board') },
  ];
  const sortOptions = [
    { value: 'updated', label: t('label.last-updated') },
    { value: 'name', label: t('label.name') },
  ];

  return (
    <Box
      align="center"
      className="tw:@container tw:gap-x-2.5! tw:gap-y-2.5! tw:border-b tw:border-secondary tw:bg-surface tw:px-3 tw:sm:px-6 tw:pt-3.5 tw:pb-3"
      gap={2}
      wrap="wrap">
      {leading}
      <FilterSelect
        bordered
        className={REGISTRY_FILTER_TRIGGER}
        label={t('label.all-entity', {
          entity: t('label.asset-type-plural'),
        })}
        options={[
          ...typeOptions,
          { value: 'agent', label: t('label.ai-agent') },
        ]}
        selectedValues={singleFilterSelection(filters.type)}
        selectionMode="single"
        triggerIcon={FilterLines}
        triggerVariant="button"
        onChange={(values) => onFilterChange('type', values[0])}
      />
      <RegistryFacet
        field="domains.fullyQualifiedName"
        value={filters.domain}
        onChange={(value) => onFilterChange('domain', value)}
      />
      <RegistryFacet
        field="dataProducts.fullyQualifiedName"
        value={filters.product}
        onChange={(value) => onFilterChange('product', value)}
      />
      <FilterSelect
        bordered
        className={REGISTRY_FILTER_TRIGGER}
        label={t('label.all-entity', { entity: t('label.status-plural') })}
        options={Object.entries(REGISTRY_STATUS_LABELS).map(([value, key]) => ({
          value,
          label: t(key),
        }))}
        selectedValues={singleFilterSelection(filters.status)}
        selectionMode="single"
        triggerVariant="button"
        onChange={(values) => onFilterChange('status', values[0])}
      />
      {filtered && (
        <Button color="link-color" size="sm" onPress={onClear}>
          {t('label.clear-all')}
        </Button>
      )}
      <Box align="center" className="tw:ms-auto tw:shrink-0" gap={2}>
        {total !== undefined && (
          <Badge color="gray" size="sm" type="pill-color">
            {total.toLocaleString()}
          </Badge>
        )}
        <FilterSelect
          bordered
          className={REGISTRY_FILTER_TRIGGER}
          label={t('label.sort-by')}
          options={sortOptions}
          selectedValues={[sort]}
          selectionMode="single"
          triggerIcon={SwitchVertical01}
          triggerVariant="button"
          onChange={(values) =>
            onFilterChange('sort', values[0] === 'name' ? 'name' : undefined)
          }
        />
        <ButtonGroup
          disallowEmptySelection
          aria-label={t('label.view-mode')}
          selectedKeys={[view]}
          selectionMode="single"
          size="sm"
          onSelectionChange={(keys) => {
            const selected = Array.from(keys)[0];
            if (selected) {
              onFilterChange('view', String(selected));
            }
          }}>
          {views.map((item) => (
            <ButtonGroupItem
              aria-label={item.label}
              className="tw:px-1.5 tw:xl:px-2"
              iconLeading={item.icon}
              id={item.id}
              key={item.id}
            />
          ))}
        </ButtonGroup>
      </Box>
    </Box>
  );
}
