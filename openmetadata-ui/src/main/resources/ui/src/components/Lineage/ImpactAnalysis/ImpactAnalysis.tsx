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
import { Box, Card } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { useCallback, useEffect, useMemo, useRef, type FC } from 'react';
import { FULLSCREEN_QUERY_PARAM_KEY } from '../../../constants/constants';
import { LineageDirection } from '../../../generated/api/lineage/lineageQuery';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { getLineageImpactCSV } from '../../../rest/lineageAPI';
import { downloadCsv } from '../../../utils/Export/ExportUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import CustomControlsComponent from '../../Entity/EntityLineage/CustomControls.component';
import LineageTable from '../../LineageTable/LineageTable';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import { useLineageHandlers } from '../Lineage/LineageHandlersContext';
import type { ImpactAnalysisProps } from './ImpactAnalysis.types';
import ImpactOptionsBar from './ImpactOptionsBar';
import ImpactResults from './ImpactResults';
import ImpactTools from './ImpactTools';
import ImpactViewSwitch from './ImpactViewSwitch';
import { useImpactAnalysis } from './useImpactAnalysis';

/** Far enough for any lineage; the server stops at its own limits. */
const ANY_DEPTH = 10_000;

/** The answer while the lineage tables are switched off. */
const SERVICE_UNAVAILABLE = 503;

/**
 * What a change to an asset, or to some of its columns, affects. The table, the
 * graph, the CSV, a saved analysis and a message to the owners all send the one
 * query that the options and the filters make.
 */
const ImpactAnalysis: FC<ImpactAnalysisProps> = ({ entity, entityType }) => {
  const { search: linkQuery } = useCustomLocation();
  const { updateEntityData } = useLineageHandlers();
  const analysis = useImpactAnalysis({ entity, entityType });
  const { options, query, error } = analysis;

  const updateEntityDataRef = useRef(updateEntityData);
  updateEntityDataRef.current = updateEntityData;
  useEffect(() => {
    updateEntityDataRef.current(entityType, entity, false);
  }, [entityType, entity]);

  const { id = '', name, displayName, fullyQualifiedName } = entity;
  const root = useMemo(
    () => ({ id, type: entityType, name, displayName, fullyQualifiedName }),
    [id, entityType, name, displayName, fullyQualifiedName]
  );
  const aggregationDepths = useMemo(() => {
    const depth = options.toDepth ?? ANY_DEPTH;
    const isUpstream = options.direction === LineageDirection.Upstream;

    return {
      upstreamDepth: isUpstream ? depth : 0,
      downstreamDepth: isUpstream ? 0 : depth,
    };
  }, [options.direction, options.toDepth]);
  const handleExport = useCallback(async () => {
    try {
      downloadCsv(
        await getLineageImpactCSV(query),
        `${name}_impact_analysis.csv`
      );
    } catch (exportError) {
      showErrorToast(exportError as AxiosError);
    }
  }, [query, name]);

  if (
    error instanceof AxiosError &&
    error.response?.status === SERVICE_UNAVAILABLE
  ) {
    return <LineageTable entity={entity} />;
  }

  return (
    <Card
      className={classNames('lineage-card tw:flex tw:flex-col', {
        isFullScreen:
          new URLSearchParams(linkQuery).get(FULLSCREEN_QUERY_PARAM_KEY) ===
          'true',
      })}
      data-testid="impact-analysis"
      variant="default">
      <div className="lineage-card-head tw:border-b tw:border-secondary tw:px-6 tw:py-4">
        <CustomControlsComponent
          aggregationDepths={aggregationDepths}
          impactLevel={EImpactLevel.TableLevel}
          searchValue={analysis.search}
          onExport={() => void handleExport()}
          onPageReset={analysis.onPageReset}
          onSearchValueChange={analysis.onSearch}
        />
      </div>
      <Card.Content className="lineage-container tw:overflow-y-auto tw:p-5">
        <Box direction="col" gap={5}>
          <ImpactOptionsBar
            columnOptions={analysis.columnOptions}
            options={options}
            onChange={analysis.onOptionsChange}
          />
          <Box direction="row" justify="between">
            <ImpactTools query={query} root={root} />
            <ImpactViewSwitch
              view={options.view}
              onChange={analysis.onOptionsChange}
            />
          </Box>
          <ImpactResults analysis={analysis} root={root} />
        </Box>
      </Card.Content>
    </Card>
  );
};

export default ImpactAnalysis;
