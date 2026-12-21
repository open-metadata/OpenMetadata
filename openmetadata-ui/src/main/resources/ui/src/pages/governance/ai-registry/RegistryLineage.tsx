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

import { Box } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import LineageTabContent from '../../../components/Explore/EntitySummaryPanel/LineageTab/LineageTabContent';
import { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import { getLineageDataByFQN } from '../../../rest/lineageAPI';

export default function RegistryLineage({
  type,
  fqn,
}: {
  type: RegistryAssetType;
  fqn: string;
}) {
  const [filter, setFilter] = useState<'upstream' | 'downstream'>('upstream');
  const query = useQuery({
    queryKey: ['registry-lineage', type, fqn],
    queryFn: () => getLineageDataByFQN({ entityType: type, fqn }),
  });
  if (query.isLoading) {
    return <Loader />;
  }
  if (!query.data || query.isError) {
    return (
      <Box className="tw:relative tw:min-h-64">
        <SomethingWentWrongPlaceholder onReload={() => void query.refetch()} />
      </Box>
    );
  }

  return (
    <LineageTabContent
      entityFqn={fqn}
      filter={filter}
      lineageData={query.data}
      onFilterChange={setFilter}
    />
  );
}
