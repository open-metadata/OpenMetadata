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

import { FilterSelect } from '@openmetadata/ui-core-components';
import { DataProduct, Globe01 } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AI_REGISTRY_ASSETS } from '../../../constants/aiRegistry.constants';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { postAggregateFieldOptions } from '../../../rest/miscAPI';

import { singleFilterSelection } from './RegistryBrowse.utils';

import { REGISTRY_FILTER_TRIGGER } from './RegistryPresentation.constants';

interface RegistryFacetProps {
  field: 'domains.fullyQualifiedName' | 'dataProducts.fullyQualifiedName';
  value?: string;
  onChange: (value?: string) => void;
}

export default function RegistryFacet({
  field,
  value,
  onChange,
}: RegistryFacetProps) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState('');
  const query = useDebouncedValue(search, 250);
  const activeDomain = useDomainStore((state) => state.activeDomain);
  const options = useQuery({
    queryKey: ['ai-registry-facet', field, query, activeDomain],
    enabled: open,
    queryFn: async () => {
      const { data } = await postAggregateFieldOptions({
        index: AI_REGISTRY_ASSETS.map((asset) => asset.searchIndex).join(','),
        fieldName: field,
        fieldValue: query,
        query: '*',
        size: 25,
      });
      const buckets =
        data.aggregations[`sterms#${field}`]?.buckets ??
        data.aggregations[field]?.buckets ??
        [];

      return buckets.map((bucket) => ({
        value: bucket.key,
        label: bucket.key,
        count: bucket.doc_count,
      }));
    },
  });
  const isDomain = field === 'domains.fullyQualifiedName';

  return (
    <FilterSelect
      bordered
      searchable
      className={REGISTRY_FILTER_TRIGGER}
      emptyState={
        options.isError ? t('message.something-went-wrong') : undefined
      }
      isLoading={options.isFetching}
      label={t('label.any-entity', {
        entity: t(
          isDomain ? 'label.domain-lowercase' : 'label.data-product-lowercase'
        ),
      })}
      options={options.data ?? []}
      selectedValues={singleFilterSelection(value)}
      selectionMode="single"
      triggerIcon={isDomain ? Globe01 : DataProduct}
      triggerVariant="button"
      onChange={(values) => onChange(values[0])}
      onOpenChange={(isOpen) => {
        setOpen(isOpen);
        if (!isOpen) {
          setSearch('');
        }
      }}
      onSearch={setSearch}
    />
  );
}
