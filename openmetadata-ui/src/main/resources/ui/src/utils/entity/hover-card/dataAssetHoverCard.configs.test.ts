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
import type { TFunction } from 'i18next';
import { EntityType } from '../../../enums/entity.enum';
import { APIRequestMethod } from '../../../generated/entity/data/apiEndpoint';
import {
  PipelineState,
  StatusType,
} from '../../../generated/entity/data/pipeline';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import {
  API_COLLECTION_HOVER_CARD_CONFIG,
  API_ENDPOINT_HOVER_CARD_CONFIG,
  CHART_HOVER_CARD_CONFIG,
  CONTAINER_HOVER_CARD_CONFIG,
  DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG,
  DASHBOARD_HOVER_CARD_CONFIG,
  DIRECTORY_HOVER_CARD_CONFIG,
  FILE_HOVER_CARD_CONFIG,
  getEndpointPath,
  METRIC_HOVER_CARD_CONFIG,
  MLMODEL_HOVER_CARD_CONFIG,
  PIPELINE_HOVER_CARD_CONFIG,
  QUERY_HOVER_CARD_CONFIG,
  SEARCH_INDEX_HOVER_CARD_CONFIG,
  SPREADSHEET_HOVER_CARD_CONFIG,
  STORED_PROCEDURE_HOVER_CARD_CONFIG,
  TOPIC_HOVER_CARD_CONFIG,
  WORKSHEET_HOVER_CARD_CONFIG,
} from './dataAssetHoverCard.configs';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardConfig, HoverCardView } from './hoverCard.types';

jest.mock('../../date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../date-time/DateTimeUtils'),
  getCronDescription: (cron: string) => `cron(${cron})`,
}));

const t = ((key: string) => key) as unknown as TFunction;

const OWNER = { id: 'u1', type: 'user', name: 'aaron', displayName: 'Aaron' };
const TIER = {
  tagFQN: 'Tier.Tier1',
  name: 'Tier1',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};
const ref = (id: string) => ({ id, type: 'entity', name: id });
const refs = (count: number) =>
  Array.from({ length: count }, (_, index) => ref(`ref-${index}`));

const toCard = <E>(config: HoverCardConfig<E>, entity: E, fqn = 'svc.asset') =>
  config.toCard(entity, fqn, t);

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const rowIds = (view: HoverCardView) => view.rows.map((row) => row.id);

describe('data asset hover-card configs', () => {
  it('registers every data asset type of the design', () => {
    expect(
      [
        EntityType.TOPIC,
        EntityType.DASHBOARD,
        EntityType.CHART,
        EntityType.DASHBOARD_DATA_MODEL,
        EntityType.PIPELINE,
        EntityType.MLMODEL,
        EntityType.CONTAINER,
        EntityType.SEARCH_INDEX,
        EntityType.STORED_PROCEDURE,
        EntityType.API_COLLECTION,
        EntityType.API_ENDPOINT,
        EntityType.METRIC,
        EntityType.QUERY,
        EntityType.DIRECTORY,
        EntityType.FILE,
        EntityType.SPREADSHEET,
        EntityType.WORKSHEET,
      ].filter((type) => !HOVER_CARD_CONFIGS[type])
    ).toEqual([]);
  });

  it('asks every type for owners and tags, so the Owner row and the Tier pill have data', () => {
    const dataAssetConfigs = Object.entries(HOVER_CARD_CONFIGS)
      .filter(
        ([type]) =>
          type !== EntityType.TABLE_COLUMN &&
          HOVER_CARD_FAMILY_BY_TYPE[type] === 'data'
      )
      .map(([, config]) => config);

    // A column has no owners of its own; every data asset does.
    for (const config of dataAssetConfigs) {
      expect(config?.fields.split(',')).toEqual(
        expect.arrayContaining(['owners', 'tags'])
      );
    }
  });

  it.each([
    [EntityType.CONTAINER, CONTAINER_HOVER_CARD_CONFIG],
    [EntityType.METRIC, METRIC_HOVER_CARD_CONFIG],
    [EntityType.QUERY, QUERY_HOVER_CARD_CONFIG],
    [EntityType.PIPELINE, PIPELINE_HOVER_CARD_CONFIG],
    [EntityType.DIRECTORY, DIRECTORY_HOVER_CARD_CONFIG],
    [EntityType.FILE, FILE_HOVER_CARD_CONFIG],
    [EntityType.SPREADSHEET, SPREADSHEET_HOVER_CARD_CONFIG],
    [EntityType.WORKSHEET, WORKSHEET_HOVER_CARD_CONFIG],
  ])(
    '%s fetches with its own fields, because the shared fetcher would drop them',
    (_type, config) => {
      expect(config.fetch).toBeDefined();
    }
  );

  it('leaves the other types on the shared fetcher, which passes the fields through', () => {
    for (const type of [
      EntityType.TOPIC,
      EntityType.DASHBOARD,
      EntityType.CHART,
      EntityType.DASHBOARD_DATA_MODEL,
      EntityType.MLMODEL,
      EntityType.SEARCH_INDEX,
      EntityType.STORED_PROCEDURE,
      EntityType.API_COLLECTION,
      EntityType.API_ENDPOINT,
    ]) {
      expect(HOVER_CARD_CONFIGS[type]?.fetch).toBeUndefined();
    }
  });

  describe('a sparse entity', () => {
    it.each([
      ['topic', TOPIC_HOVER_CARD_CONFIG, { partitions: undefined }],
      ['dashboard', DASHBOARD_HOVER_CARD_CONFIG, {}],
      ['chart', CHART_HOVER_CARD_CONFIG, {}],
      ['data model', DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG, {}],
      ['pipeline', PIPELINE_HOVER_CARD_CONFIG, {}],
      ['ML model', MLMODEL_HOVER_CARD_CONFIG, {}],
      ['container', CONTAINER_HOVER_CARD_CONFIG, {}],
      ['search index', SEARCH_INDEX_HOVER_CARD_CONFIG, {}],
      ['stored procedure', STORED_PROCEDURE_HOVER_CARD_CONFIG, {}],
      ['API collection', API_COLLECTION_HOVER_CARD_CONFIG, {}],
      ['API endpoint', API_ENDPOINT_HOVER_CARD_CONFIG, {}],
      ['metric', METRIC_HOVER_CARD_CONFIG, {}],
      ['query', QUERY_HOVER_CARD_CONFIG, { query: '' }],
      ['directory', DIRECTORY_HOVER_CARD_CONFIG, {}],
      ['file', FILE_HOVER_CARD_CONFIG, {}],
      ['spreadsheet', SPREADSHEET_HOVER_CARD_CONFIG, {}],
      ['worksheet', WORKSHEET_HOVER_CARD_CONFIG, {}],
    ] as Array<[string, HoverCardConfig, Record<string, unknown>]>)(
      'a %s with only a name has no values, no status and an empty Owner row',
      (_label, config, extra) => {
        const view = toCard(config, { id: 'x', name: 'asset', ...extra });

        expect(view.title).toBe('asset');
        expect(view.status).toBeUndefined();
        expect(view.badges ?? []).toEqual([]);
        expect(view.code || undefined).toBeUndefined();
        expect(view.pills.every((pill) => pill.value === undefined)).toBe(true);
        expect(view.rows).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              id: 'owners',
              people: [],
              showWhenEmpty: true,
            }),
          ])
        );
        expect(view.rows.some((row) => row.kind === 'text')).toBe(false);
      }
    );
  });

  it('topic: partitions, retention and replicas; Tier first', () => {
    const view = toCard(TOPIC_HOVER_CARD_CONFIG, {
      id: 't',
      service: ref('svc'),
      name: 'customer_events',
      partitions: 12,
      retentionTime: 7 * 24 * 60 * 60 * 1000,
      replicationFactor: 3,
      owners: [OWNER],
      tags: [TIER],
    });

    expect(view.pills.map((pill) => pill.id)).toEqual([
      'tier',
      'partitions',
      'retention',
      'replicas',
    ]);
    expect(pillValues(view)).toEqual(
      expect.objectContaining({ partitions: 12, retention: '7d', replicas: 3 })
    );
    expect(rowIds(view)).toEqual(['owners']);
  });

  it('topic: a retention of -1 (no time limit) reads as unlimited, not as missing', () => {
    expect(
      pillValues(
        toCard(TOPIC_HOVER_CARD_CONFIG, {
          id: 't',
          service: ref('svc'),
          name: 'audit_log',
          partitions: 1,
          retentionTime: -1,
        })
      ).retention
    ).toBe('label.unlimited');
  });

  it('dashboard, chart and data model count their charts, models, dashboards and columns', () => {
    expect(
      pillValues(
        toCard(DASHBOARD_HOVER_CARD_CONFIG, {
          id: 'd',
          service: ref('svc'),
          name: 'sales',
          charts: refs(8),
          dataModels: refs(2),
        })
      )
    ).toEqual({ charts: 8, 'data-models': 2 });
    expect(
      pillValues(
        toCard(CHART_HOVER_CARD_CONFIG, {
          id: 'c',
          service: ref('svc'),
          name: 'revenue',
          dashboards: refs(3),
        })
      )
    ).toEqual({ dashboards: 3 });
    expect(
      pillValues(
        toCard(DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG, {
          id: 'm',
          name: 'orders_model',
          columns: Array.from({ length: 18 }, (_, i) => ({
            name: `c${i}`,
            dataType: 'INT',
          })),
        } as never)
      )
    ).toEqual({ columns: 18 });
  });

  it('a dashboard with no charts shows 0, not a hidden pill', () => {
    expect(
      pillValues(
        toCard(DASHBOARD_HOVER_CARD_CONFIG, {
          id: 'd',
          service: ref('svc'),
          name: 'sales',
          charts: [],
        })
      ).charts
    ).toBe(0);
  });

  it.each([
    [StatusType.Successful, 'success', 'label.last-run-succeeded'],
    [StatusType.Failed, 'error', 'label.last-run-failed'],
    [StatusType.Pending, 'brand', 'label.last-run-pending'],
    [StatusType.Skipped, 'gray', 'label.last-run-skipped'],
  ])(
    'pipeline: a %s last run is a %s status line with its time',
    (executionStatus, status, label) => {
      const view = toCard(PIPELINE_HOVER_CARD_CONFIG, {
        id: 'p',
        service: ref('svc'),
        name: 'customer_profiles',
        pipelineStatus: { executionStatus, timestamp: 1_700_000_000_000 },
      });

      expect(view.status).toEqual({ status, label, time: 1_700_000_000_000 });
    }
  );

  it('pipeline: schedule as a phrase, state and task count; Deleted wins over the last run', () => {
    const view = toCard(PIPELINE_HOVER_CARD_CONFIG, {
      id: 'p',
      service: ref('svc'),
      name: 'customer_profiles',
      scheduleInterval: '0 6 * * *',
      state: PipelineState.Inactive,
      tasks: [{ name: 'a' }, { name: 'b' }],
      deleted: true,
      updatedAt: 5,
      pipelineStatus: { executionStatus: StatusType.Failed, timestamp: 1 },
    });

    expect(pillValues(view)).toEqual({
      schedule: 'cron(0 6 * * *)',
      state: 'label.inactive',
      tasks: 2,
    });
    expect(view.status).toEqual({ status: 'deleted', time: 5 });
  });

  it('ML model: target and feature count; the ML store is a row above Owner', () => {
    const view = toCard(MLMODEL_HOVER_CARD_CONFIG, {
      id: 'ml',
      service: ref('svc'),
      name: 'churn_predictor',
      algorithm: 'XGBoost',
      target: 'churned',
      mlFeatures: Array.from({ length: 24 }, (_, i) => ({ name: `f${i}` })),
      mlStore: { storage: 's3://ml/churn' },
    });

    expect(pillValues(view)).toEqual({ target: 'churned', features: 24 });
    expect(view.rows[0]).toEqual({
      kind: 'text',
      id: 'ml-store',
      label: 'label.ml-store',
      text: 's3://ml/churn',
    });
    expect(rowIds(view)).toEqual(['ml-store', 'owners']);
  });

  it('container: object count, size and the prefix row', () => {
    const view = toCard(CONTAINER_HOVER_CARD_CONFIG, {
      id: 'c',
      name: 'raw_events',
      service: ref('s3'),
      numberOfObjects: 48_100,
      size: 1024 * 1024,
      prefix: 's3://lake/raw/events/',
    });

    expect(pillValues(view)).toEqual({ objects: 48_100, size: '1.00 MB' });
    expect(rowIds(view)).toEqual(['prefix', 'owners']);
  });

  it('search index counts its fields; a stored procedure shows only the path and Owner', () => {
    expect(
      pillValues(
        toCard(SEARCH_INDEX_HOVER_CARD_CONFIG, {
          id: 's',
          name: 'customer_search',
          fields: refs(36) as never,
        } as never)
      )
    ).toEqual({ fields: 36 });

    const procedure = toCard(
      STORED_PROCEDURE_HOVER_CARD_CONFIG,
      {
        id: 'p',
        name: 'refresh_dim_address',
        storedProcedureCode: {},
      } as never,
      'svc.db.schema.refresh_dim_address'
    );

    expect(procedure.pills).toEqual([]);
    expect(procedure.path).toEqual(['svc', 'db', 'schema']);
    expect(rowIds(procedure)).toEqual(['owners']);
  });

  it('API collection: endpoint count and base URL', () => {
    expect(
      pillValues(
        toCard(API_COLLECTION_HOVER_CARD_CONFIG, {
          id: 'a',
          name: 'orders',
          endpointURL: 'https://api.example.com/orders',
          apiEndpoints: refs(14),
        } as never)
      )
    ).toEqual({ endpoints: 14, 'base-url': 'https://api.example.com/orders' });
  });

  it.each([
    [APIRequestMethod.Get, 'success'],
    [APIRequestMethod.Post, 'blue'],
    [APIRequestMethod.Patch, 'warning'],
    [APIRequestMethod.Delete, 'error'],
    [APIRequestMethod.Options, 'gray'],
  ])('API endpoint: a %s badge is %s', (requestMethod, color) => {
    const view = toCard(API_ENDPOINT_HOVER_CARD_CONFIG, {
      id: 'e',
      name: 'getOrder',
      endpointURL: 'https://api.example.com/orders/%7Bid%7D',
      requestMethod,
    } as never);

    expect(view.badges).toEqual([
      { id: 'method', label: requestMethod, color },
    ]);
    expect(view.visualText).toBe('/orders/{id}');
  });

  it('API endpoint: request and response field counts', () => {
    const view = toCard(API_ENDPOINT_HOVER_CARD_CONFIG, {
      id: 'e',
      name: 'getOrder',
      requestSchema: { schemaFields: refs(2) },
      responseSchema: { schemaFields: refs(17) },
    } as never);

    expect(pillValues(view)).toEqual({
      'request-fields': 2,
      'response-fields': 17,
    });
  });

  it.each([
    ['https://api.example.com/orders/%7Bid%7D', '/orders/{id}'],
    ['/orders/{id}', '/orders/{id}'],
    [undefined, undefined],
  ])('getEndpointPath(%s) is %s', (url, path) => {
    expect(getEndpointPath(url)).toBe(path);
  });

  it('metric: unit, granularity and expression language; related metrics below Owner', () => {
    const view = toCard(METRIC_HOVER_CARD_CONFIG, {
      id: 'm',
      name: 'aov',
      unitOfMeasurement: 'DOLLARS',
      granularity: 'MONTH',
      metricExpression: { language: 'SQL', code: 'SELECT 1' },
      relatedMetrics: [ref('revenue')],
    } as never);

    expect(pillValues(view)).toEqual({
      unit: 'label.dollars',
      granularity: 'label.month',
      expression: 'SQL',
    });
    expect(rowIds(view)).toEqual(['owners', 'related-metrics']);
  });

  it('metric: a custom unit wins over the enum', () => {
    const view = toCard(METRIC_HOVER_CARD_CONFIG, {
      id: 'm',
      name: 'aov',
      unitOfMeasurement: 'OTHER',
      customUnitOfMeasurement: 'Orders per hour',
    } as never);

    expect(pillValues(view).unit).toBe('Orders per hour');
  });

  it('query: the SQL as the code preview, duration and when it ran; no View more', () => {
    const view = toCard(QUERY_HOVER_CARD_CONFIG, {
      id: 'q',
      name: 'top_customers',
      query: 'SELECT customer_id FROM orders',
      duration: 2400,
      queryDate: 1_700_000_000_000,
    } as never);

    expect(view.code).toBe('SELECT customer_id FROM orders');
    expect(pillValues(view)).toEqual({
      duration: '2.4s',
      ran: new Date(1_700_000_000_000),
    });
    expect(QUERY_HOVER_CARD_CONFIG.viewMoreHref?.('svc.q')).toBeUndefined();
  });

  it('directory: files, folders and total size', () => {
    expect(
      pillValues(
        toCard(DIRECTORY_HOVER_CARD_CONFIG, {
          id: 'd',
          name: 'finance',
          service: ref('drive'),
          numberOfFiles: 124,
          numberOfSubDirectories: 8,
          totalSize: 1024,
        })
      )
    ).toEqual({ files: 124, folders: 8, 'total-size': '1.00 KB' });
  });

  it('file and spreadsheet: Owner, then Modified by', () => {
    const file = toCard(FILE_HOVER_CARD_CONFIG, {
      id: 'f',
      name: 'Q3_forecast.pdf',
      service: ref('drive'),
      size: 2048,
      modifiedTime: 1_700_000_000_000,
      lastModifiedBy: OWNER,
    });

    expect(pillValues(file)).toEqual({
      size: '2.00 KB',
      modified: new Date(1_700_000_000_000),
    });
    expect(rowIds(file)).toEqual(['owners', 'modified-by']);
    expect(file.rows[1]).toEqual(expect.objectContaining({ people: [OWNER] }));

    const spreadsheet = toCard(SPREADSHEET_HOVER_CARD_CONFIG, {
      id: 's',
      name: 'Budget 2026',
      service: ref('drive'),
      worksheets: refs(6),
    });

    expect(pillValues(spreadsheet)).toEqual({
      worksheets: 6,
      modified: undefined,
    });
    expect(rowIds(spreadsheet)).toEqual(['owners', 'modified-by']);
  });

  it('worksheet: rows and columns, falling back to the column list', () => {
    expect(
      pillValues(
        toCard(WORKSHEET_HOVER_CARD_CONFIG, {
          id: 'w',
          name: 'Q1 actuals',
          service: ref('drive'),
          spreadsheet: ref('budget'),
          rowCount: 1240,
          columns: Array.from({ length: 18 }, (_, i) => ({
            name: `c${i}`,
            dataType: 'STRING',
          })),
        } as never)
      )
    ).toEqual({ rows: 1240, columns: 18 });
  });
});
