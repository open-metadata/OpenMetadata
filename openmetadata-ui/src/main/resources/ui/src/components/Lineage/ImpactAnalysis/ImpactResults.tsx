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
import { Alert } from '@openmetadata/ui-core-components';
import type { AxiosError } from 'axios';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { EntityReference } from '../../../generated/type/entityReference';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getErrorText } from '../../../utils/StringUtils';
import {
  ImpactView,
  type ImpactRow,
  type ImpactTableRow,
} from './ImpactAnalysis.types';
import ImpactBulkActions from './ImpactBulkActions';
import ImpactGraph from './ImpactGraph';
import ImpactPathsDrawer from './ImpactPathsDrawer';
import ImpactSummary from './ImpactSummary';
import ImpactTable from './ImpactTable';
import type { useImpactAnalysis } from './useImpactAnalysis';

interface ImpactResultsProps {
  root: EntityReference;
  analysis: ReturnType<typeof useImpactAnalysis>;
}

/** The answer: its totals, then the affected assets as rows or as a drawing. */
const ImpactResults = ({ root, analysis }: ImpactResultsProps) => {
  const { t } = useTranslation();
  const {
    answer,
    error,
    isLoading,
    options,
    paging,
    query,
    search,
    onOptionsChange,
  } = analysis;
  const [selected, setSelected] = useState<ImpactTableRow[]>([]);
  const [explained, setExplained] = useState<ImpactRow>();
  const selectedAssets = useMemo(
    () => [...new Map(selected.map(({ asset }) => [asset.id, asset])).values()],
    [selected]
  );

  // Rows that the new answer may not have must not be changed with the others.
  useEffect(() => setSelected([]), [query]);

  if (error) {
    return (
      <Alert data-testid="impact-error" variant="error">
        {getErrorText(error as AxiosError, t('server.unexpected-error'))}
      </Alert>
    );
  }

  return (
    <>
      {answer ? (
        <ImpactSummary
          answer={answer}
          options={options}
          onChange={onOptionsChange}
        />
      ) : null}
      {selectedAssets.length > 0 ? (
        <ImpactBulkActions
          assets={selectedAssets}
          onClear={() => setSelected([])}
        />
      ) : null}
      {options.view === ImpactView.Table ? (
        <ImpactTable
          answer={answer}
          isLoading={isLoading}
          options={options}
          paging={paging}
          search={search}
          selected={selected}
          onExplain={setExplained}
          onSelect={setSelected}
        />
      ) : (
        <ImpactGraph
          answer={isLoading ? undefined : answer}
          options={options}
          root={root}
          onExplain={setExplained}
        />
      )}
      <ImpactPathsDrawer
        name={getEntityName(explained?.asset)}
        query={query}
        to={
          explained && {
            type: explained.asset.entityType,
            id: explained.asset.id,
          }
        }
        onClose={() => setExplained(undefined)}
      />
    </>
  );
};

export default ImpactResults;
