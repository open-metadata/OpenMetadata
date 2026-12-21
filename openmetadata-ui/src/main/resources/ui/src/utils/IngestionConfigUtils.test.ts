/*
 *  Copyright 2025 Collate.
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
import { AI_APP_MODE, DEFAULT_APP_MODE } from '../constants/appMode.constants';
import { ServiceCategory } from '../enums/service.enum';
import { PipelineType } from '../generated/api/services/ingestionPipelines/createIngestionPipeline';
import {
  IngestionPipeline,
  PipelineType as IngestionPipelineType,
  StepSummary,
} from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { useAppModeStore } from '../hooks/useAppMode';
import {
  getIngestionStatusCountData,
  getPipelineFilterPatternPatch,
  getSettingsPathFromPipelineType,
  getSyncedFilterFields,
} from './IngestionConfigUtils';

const valueByType = (summary: StepSummary | undefined, type: string) =>
  getIngestionStatusCountData(summary).find((item) => item.type === type)
    ?.value;

describe('getIngestionStatusCountData', () => {
  it('should count updated_records as Success when records is 0 (e.g. Automator)', () => {
    // Automator runs report applied changes under updated_records, not records.
    const summary = {
      name: 'Automator',
      records: 0,
      updated_records: 30,
      warnings: 0,
      errors: 0,
    } as StepSummary;

    expect(valueByType(summary, 'success')).toBe('30');
  });

  it('should count records as Success for a normal run with no updates', () => {
    const summary = { name: 'Metadata', records: 5 } as StepSummary;

    expect(valueByType(summary, 'success')).toBe('5');
  });

  it('should sum records and updated_records (disjoint successes)', () => {
    const summary = {
      name: 'Metadata',
      records: 2,
      updated_records: 3,
    } as StepSummary;

    expect(valueByType(summary, 'success')).toBe('5');
  });

  it('should map errors to Failed and warnings to Warning', () => {
    const summary = {
      name: 'Automator',
      records: 0,
      updated_records: 30,
      errors: 4,
      warnings: 2,
    } as StepSummary;

    expect(valueByType(summary, 'failed')).toBe('4');
    expect(valueByType(summary, 'warning')).toBe('2');
  });

  it('should default every count to 0 when summary is undefined', () => {
    expect(valueByType(undefined, 'success')).toBe('0');
    expect(valueByType(undefined, 'failed')).toBe('0');
    expect(valueByType(undefined, 'warning')).toBe('0');
  });
});

describe('getSettingsPathFromPipelineType', () => {
  afterEach(() => useAppModeStore.getState().setMode(DEFAULT_APP_MODE));

  it('links a settings pipeline to its application page in classic mode', () => {
    expect(getSettingsPathFromPipelineType(PipelineType.DataInsight)).toBe(
      '/settings/apps/DataInsightsApplication'
    );
    expect(
      getSettingsPathFromPipelineType(PipelineType.ElasticSearchReindex)
    ).toBe('/settings/apps/SearchIndexingApplication');
  });

  it('opens the application in the settings modal in AI mode', () => {
    useAppModeStore.getState().setMode(AI_APP_MODE);

    expect(getSettingsPathFromPipelineType(PipelineType.DataInsight)).toBe(
      '#applications/DataInsightsApplication'
    );
    expect(
      getSettingsPathFromPipelineType(PipelineType.ElasticSearchReindex)
    ).toBe('#applications/SearchIndexingApplication');
  });
});

describe('getPipelineFilterPatternPatch', () => {
  const connectionFilterFields = [
    'databaseFilterPattern',
    'schemaFilterPattern',
    'tableFilterPattern',
  ];

  const buildPipeline = (config: Record<string, unknown>) =>
    ({
      id: 'pipeline-id',
      name: 'metadata_pipeline',
      pipelineType: IngestionPipelineType.Metadata,
      sourceConfig: { config },
    } as unknown as IngestionPipeline);

  it('should replace the filters the connection form offers and keep the rest of the config', () => {
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      markDeletedTables: true,
      tableFilterPattern: { includes: [], excludes: ['old'] },
    });

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: {
        hostPort: 'localhost:5432',
        tableFilterPattern: { includes: [], excludes: ['.*big_ctas_data.*'] },
      },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([
      {
        op: 'add',
        path: '/sourceConfig/config/tableFilterPattern',
        value: { includes: [], excludes: ['.*big_ctas_data.*'] },
      },
    ]);
  });

  it('should add a filter the pipeline does not have yet, even when it is null', () => {
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      databaseFilterPattern: null,
    });
    const databaseFilterPattern = { includes: ['prod'], excludes: [] };

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: { databaseFilterPattern },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([
      {
        op: 'add',
        path: '/sourceConfig/config/databaseFilterPattern',
        value: databaseFilterPattern,
      },
    ]);
  });

  it('should keep a pipeline filter the connection does not set', () => {
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      schemaFilterPattern: { includes: ['public'], excludes: [] },
    });

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: { schemaFilterPattern: null },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([]);
  });

  it('should keep a tuned pipeline filter when the connection leaves it empty', () => {
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      schemaFilterPattern: { includes: ['public'], excludes: [] },
    });

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: {
        schemaFilterPattern: { includes: [], excludes: [] },
        tableFilterPattern: { includes: [], excludes: ['^tmp_'] },
      },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([
      {
        op: 'add',
        path: '/sourceConfig/config/tableFilterPattern',
        value: { includes: [], excludes: ['^tmp_'] },
      },
    ]);
  });

  it('should still send a filter the page sees as already matching', () => {
    const tableFilterPattern = { includes: [], excludes: ['tmp'] };
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      tableFilterPattern,
    });

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: { tableFilterPattern: { ...tableFilterPattern } },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([
      {
        op: 'add',
        path: '/sourceConfig/config/tableFilterPattern',
        value: tableFilterPattern,
      },
    ]);
  });

  it('should add the whole config to a pipeline that has none', () => {
    const pipeline = {
      id: 'pipeline-id',
      name: 'metadata_pipeline',
      pipelineType: IngestionPipelineType.Metadata,
      sourceConfig: {},
    } as unknown as IngestionPipeline;
    const tableFilterPattern = { includes: [], excludes: ['^tmp_'] };

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: { tableFilterPattern },
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([
      {
        op: 'add',
        path: '/sourceConfig/config',
        value: { tableFilterPattern },
      },
    ]);
  });

  it('should leave a pipeline filter the connection form does not offer', () => {
    const pipeline = buildPipeline({
      type: 'DatabaseMetadata',
      storedProcedureFilterPattern: { includes: [], excludes: ['tmp_.*'] },
    });

    const patch = getPipelineFilterPatternPatch({
      pipeline,
      connectionConfig: {},
      connectionFilterFields,
      serviceCategory: ServiceCategory.DATABASE_SERVICES,
    });

    expect(patch).toEqual([]);
  });
});

describe('getSyncedFilterFields', () => {
  const connectionFilterFields = ['schemaFilterPattern', 'tableFilterPattern'];

  it('should keep only the fields the connection form also offers', () => {
    expect(
      getSyncedFilterFields(
        { pipelineType: IngestionPipelineType.Metadata } as IngestionPipeline,
        ServiceCategory.DATABASE_SERVICES,
        connectionFilterFields
      )
    ).toEqual(expect.arrayContaining(connectionFilterFields));
    expect(
      getSyncedFilterFields(
        { pipelineType: IngestionPipelineType.Metadata } as IngestionPipeline,
        ServiceCategory.DATABASE_SERVICES,
        connectionFilterFields
      )
    ).not.toContain('storedProcedureFilterPattern');
  });

  it('should be empty for a pipeline type with no filter patterns', () => {
    expect(
      getSyncedFilterFields(
        {
          pipelineType: IngestionPipelineType.DataInsight,
        } as IngestionPipeline,
        ServiceCategory.DATABASE_SERVICES,
        connectionFilterFields
      )
    ).toEqual([]);
  });
});
