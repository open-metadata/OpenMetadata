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
import { useQuery } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { EntityType } from '../../../enums/entity.enum';
import type { LineageRoot } from '../../../generated/api/lineage/lineageQuery';
import { useFqn } from '../../../hooks/useFqn';
import { searchLineageNodes } from '../../../rest/lineageAPI';
import { LINEAGE_QUERY_KEY } from '../../../rest/queries/lineageQuery';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';

/** Far enough for any lineage; the server stops at its own limits. */
const ANY_DEPTH = 10_000;

interface LineageAssetSelectProps {
  label: string;
  value?: LineageRoot;
  onChange: (asset?: LineageRoot) => void;
  'data-testid': string;
}

/** Picks one asset out of the lineage of the page's asset, by searching on the server. */
const LineageAssetSelect = ({
  label,
  value,
  onChange,
  'data-testid': testId,
}: LineageAssetSelectProps) => {
  const { t } = useTranslation();
  const { fqn } = useFqn();
  const { entityType } = useRequiredParams<{ entityType: EntityType }>();
  const [search, setSearch] = useState('');
  const [isOpen, setIsOpen] = useState(false);
  const { data: assets = [], isFetching } = useQuery({
    queryKey: [...LINEAGE_QUERY_KEY, 'assets', fqn, entityType, search],
    queryFn: ({ signal }) =>
      searchLineageNodes(
        {
          fqn,
          type: entityType,
          upstreamDepth: ANY_DEPTH,
          downstreamDepth: ANY_DEPTH,
        },
        search,
        undefined,
        signal
      ),
    enabled: isOpen,
  });
  const options = useMemo(
    () =>
      assets.map((asset) => ({
        value: asset.fullyQualifiedName ?? '',
        label: getEntityName(asset),
        description: asset.fullyQualifiedName,
      })),
    [assets]
  );
  const handleChange = ([selected]: string[]) => {
    const asset = assets.find(
      ({ fullyQualifiedName }) => fullyQualifiedName === selected
    );
    onChange(
      asset
        ? {
            type: String(asset.entityType),
            fullyQualifiedName: asset.fullyQualifiedName,
          }
        : undefined
    );
  };

  return (
    <FilterSelect
      hideCounts
      searchable
      data-testid={testId}
      isLoading={isFetching}
      isOpen={isOpen}
      label={label}
      options={options}
      placeholder={t('label.none')}
      resolveMissingLabel={(selected) => selected}
      selectedValues={
        value?.fullyQualifiedName ? [value.fullyQualifiedName] : []
      }
      selectionMode="single"
      triggerVariant="input"
      onChange={handleChange}
      onOpenChange={setIsOpen}
      onSearch={setSearch}
    />
  );
};

export default LineageAssetSelect;
