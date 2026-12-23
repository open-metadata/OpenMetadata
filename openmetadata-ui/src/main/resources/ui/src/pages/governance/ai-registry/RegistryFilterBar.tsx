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
  CheckCircle,
  Columns03,
  FilterFunnel01,
  Grid01,
  List,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import Searchbar from '../../../components/common/SearchBarComponent/SearchBar.component';
import { AI_REGISTRY_ASSETS } from '../../../constants/aiRegistry.constants';
import {
  RegistryFilters,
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
  search: string;
  view: RegistryView;
  total?: number;
  filtered: boolean;
  canRegister: boolean;
  onClear: () => void;
  onRegister: () => void;
  onFilterChange: (
    key: keyof RegistryFilters | 'q' | 'view',
    value?: string
  ) => void;
}

export default function RegistryFilterBar({
  filters,
  search,
  view,
  total,
  filtered,
  canRegister,
  onClear,
  onRegister,
  onFilterChange,
}: RegistryFilterBarProps) {
  const { t } = useTranslation();
  const [showFilters, setShowFilters] = useState(true);
  const typeOptions = AI_REGISTRY_ASSETS.map((asset) => ({
    value: String(asset.entityType),
    label: t(asset.labelKey),
  }));
  const views = [
    { id: 'table', icon: List, label: t('label.table') },
    { id: 'cards', icon: Grid01, label: t('label.grid') },
    { id: 'board', icon: Columns03, label: t('label.status-board') },
  ];

  return (
    <Box
      align="center"
      className="tw:@container tw:gap-x-2.5! tw:gap-y-2.5! tw:border-b tw:border-secondary tw:bg-surface tw:px-3 tw:sm:px-6 tw:pt-3.5 tw:pb-3"
      gap={2}
      wrap="wrap">
      <Searchbar
        removeMargin
        containerClassName="tw:w-full tw:min-w-0 tw:sm:w-85! tw:[&_[role=group]]:shadow-none"
        placeholder={t('label.search-registry-assets')}
        searchValue={search}
        typingInterval={250}
        onSearch={(value) => onFilterChange('q', value)}
      />
      {showFilters && (
        <>
          <FilterSelect
            bordered
            className={REGISTRY_FILTER_TRIGGER}
            label={t('label.any-entity', {
              entity: t('label.type-lowercase'),
            })}
            options={[
              ...typeOptions,
              { value: 'agent', label: t('label.ai-agent') },
            ]}
            selectedValues={singleFilterSelection(filters.type)}
            selectionMode="single"
            triggerIcon={Grid01}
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
            label={t('label.any-status')}
            options={Object.entries(REGISTRY_STATUS_LABELS).map(
              ([value, key]) => ({ value, label: t(key) })
            )}
            selectedValues={singleFilterSelection(filters.status)}
            selectionMode="single"
            triggerIcon={CheckCircle}
            triggerVariant="button"
            onChange={(values) => onFilterChange('status', values[0])}
          />
        </>
      )}
      <Button
        aria-expanded={showFilters}
        className="tw:h-10 tw:px-3 tw:[&_svg]:size-3.5"
        color="secondary"
        iconLeading={FilterFunnel01}
        size="md"
        onPress={() => setShowFilters(!showFilters)}>
        {t('label.filter-plural')}
      </Button>
      {filtered && (
        <Button color="link-color" size="sm" onPress={onClear}>
          {t('label.clear-all')}
        </Button>
      )}
      <Box
        align="center"
        className="tw:min-w-0 tw:flex-auto tw:max-sm:basis-full tw:max-sm:flex-wrap tw:overflow-x-auto tw:[scrollbar-width:thin]"
        gap={2}>
        {canRegister && (
          <Button
            aria-label={t('label.register-ai-asset')}
            className="tw:h-10 tw:gap-1 tw:px-3 tw:[&_svg]:size-3.5"
            color="primary"
            iconLeading={Plus}
            size="sm"
            onPress={onRegister}>
            {t('label.register')}
          </Button>
        )}
        <Box align="center" className="tw:ms-auto tw:shrink-0" gap={1}>
          {total !== undefined && (
            <Badge color="gray" size="sm" type="pill-color">
              {total.toLocaleString()}
            </Badge>
          )}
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
    </Box>
  );
}
