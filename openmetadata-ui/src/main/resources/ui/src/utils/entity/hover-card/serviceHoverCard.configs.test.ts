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
import type { Database } from '../../../generated/entity/data/database';
import type { DatabaseSchema } from '../../../generated/entity/data/databaseSchema';
import { StatusType } from '../../../generated/entity/services/connections/testConnectionResult';
import {
  IngestionPipeline,
  PipelineState,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import {
  getDatabaseDetailsByFQN,
  getDatabaseSchemaDetailsByFQN,
  getDatabaseSchemas,
} from '../../../rest/databaseAPI';
import {
  getIngestionPipelineByFqn,
  getIngestionPipelines,
} from '../../../rest/ingestionPipelineAPI';
import { getServiceByFQN } from '../../../rest/serviceAPI';
import { getTableList } from '../../../rest/tableAPI';
import entityUtilClassBase from '../../EntityUtilClassBase';
import serviceUtilClassBase from '../../ServiceUtilClassBase';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import type { HoverCardView } from './hoverCard.types';
import {
  createServiceHoverCardConfig,
  DATABASE_HOVER_CARD_CONFIG,
  DATABASE_SCHEMA_HOVER_CARD_CONFIG,
  HoverCardService,
  INGESTION_PIPELINE_HOVER_CARD_CONFIG,
  SERVICE_HOVER_CARD_TYPES,
  SERVICE_PIPELINE_LOOKUP_LIMIT,
} from './serviceHoverCard.configs';

jest.mock('../../../rest/databaseAPI', () => ({
  getDatabaseDetailsByFQN: jest.fn(),
  getDatabaseSchemaDetailsByFQN: jest.fn(),
  getDatabaseSchemas: jest.fn(),
}));

jest.mock('../../../rest/tableAPI', () => ({
  getTableList: jest.fn(),
}));

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelineByFqn: jest.fn(),
  getIngestionPipelines: jest.fn(),
}));

jest.mock('../../../rest/serviceAPI', () => ({
  getServiceByFQN: jest.fn(),
}));

jest.mock('../../date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../date-time/DateTimeUtils'),
  ensureCronstrueLoaded: jest.fn().mockResolvedValue(undefined),
  getCronDescription: (cron: string) => `cron(${cron})`,
}));

// Keys stay readable, with their interpolation values, so a test can tell
// "2 pipelines" from "0 pipelines" and "Enabled, deployed" from "Disabled".
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const OWNER = { id: 'u1', type: 'user', name: 'aaron', displayName: 'Aaron' };
const RUNNER = {
  id: 'r1',
  type: 'ingestionRunner',
  name: 'collate-runner-1',
};
const TIER = {
  tagFQN: 'Tier.Tier1',
  name: 'Tier1',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};
const TESTED_AT = 1_733_380_000_000;
const DATABASE_SERVICE = createServiceHoverCardConfig(
  EntityType.DATABASE_SERVICE
);

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const pipeline = (
  overrides: Partial<IngestionPipeline> = {}
): IngestionPipeline =>
  ({
    name: 'snowflake_prod_metadata',
    pipelineType: PipelineType.Metadata,
    ...overrides,
  } as IngestionPipeline);

const pipelineRun = (
  timestamp: number,
  pipelineState = PipelineState.Success
) => pipeline({ pipelineStatuses: [{ pipelineState, timestamp }] });

describe('service and hierarchy hover-card configs', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('registers all 13 service kinds, database, schema and ingestion pipeline', () => {
    expect(SERVICE_HOVER_CARD_TYPES).toHaveLength(13);
    expect(
      [
        ...SERVICE_HOVER_CARD_TYPES,
        EntityType.DATABASE,
        EntityType.DATABASE_SCHEMA,
        EntityType.INGESTION_PIPELINE,
      ].filter((type) => !HOVER_CARD_CONFIGS[type])
    ).toEqual([]);
  });

  it('draws them in the services and hierarchy family', () => {
    for (const type of [
      ...SERVICE_HOVER_CARD_TYPES,
      EntityType.DATABASE,
      EntityType.DATABASE_SCHEMA,
      EntityType.INGESTION_PIPELINE,
    ]) {
      expect(entityUtilClassBase.getHoverCardFamily(type)).toBe('service');
    }
  });

  describe('service', () => {
    const service: HoverCardService = {
      name: 'snowflake_prod',
      serviceType: 'Snowflake',
      owners: [OWNER],
      tags: [TIER],
      ingestionRunner: RUNNER,
      testConnectionResult: {
        status: StatusType.Successful,
        lastUpdatedAt: TESTED_AT,
        steps: [],
      },
    };

    it.each(SERVICE_HOVER_CARD_TYPES)(
      '%s reads its own /services/<kind>s route with the card fields',
      async (type) => {
        (getServiceByFQN as jest.Mock).mockResolvedValue(service);

        await HOVER_CARD_CONFIGS[type]?.fetch?.(
          'snowflake_prod',
          'owners,tags'
        );

        expect(getServiceByFQN).toHaveBeenCalledWith(
          `${type}s`,
          'snowflake_prod',
          { fields: 'owners,tags', include: 'all' }
        );
      }
    );

    it('shows the connection test, the connector logo, Tier, Runner and Owner', () => {
      const view = DATABASE_SERVICE.toCard(service, 'snowflake_prod', t);

      expect(view.status).toEqual({
        status: 'success',
        label: 'label.connection-ok',
        time: TESTED_AT,
      });
      expect(view.iconSrc).toBe(
        serviceUtilClassBase.getServiceLogo('Snowflake')
      );
      expect(view.pills.map((pill) => pill.id)).toEqual(['tier', 'runner']);
      expect(pillValues(view).runner).toBe('collate-runner-1');
      expect(view.rows).toEqual([
        expect.objectContaining({ id: 'owners', people: [OWNER] }),
      ]);
    });

    it.each([
      [StatusType.Failed, 'error', 'label.connection-failed'],
      [StatusType.Running, 'brand', 'label.testing-connection'],
    ])('a %s connection test reads as %s', (status, color, label) => {
      const view = DATABASE_SERVICE.toCard(
        {
          ...service,
          testConnectionResult: { status, lastUpdatedAt: TESTED_AT, steps: [] },
        },
        'snowflake_prod',
        t
      );

      expect(view.status).toEqual({ status: color, label, time: TESTED_AT });
    });

    it('a deleted service shows Deleted over its connection test', () => {
      const view = DATABASE_SERVICE.toCard(
        { ...service, deleted: true, updatedAt: TESTED_AT + 1 },
        'snowflake_prod',
        t
      );

      expect(view.status).toEqual({ status: 'deleted', time: TESTED_AT + 1 });
    });

    it('with only a name: no status, no logo, a hidden Runner and an Owner row of "--"', () => {
      const view = DATABASE_SERVICE.toCard(
        { name: 'snowflake_prod' },
        'snowflake_prod',
        t
      );

      expect(view.status).toBeUndefined();
      expect(view.iconSrc).toBeUndefined();
      expect(pillValues(view)).toEqual({ runner: undefined });
      expect(view.rows).toEqual([
        expect.objectContaining({
          id: 'owners',
          people: [],
          showWhenEmpty: true,
        }),
      ]);
    });

    it('counts the pipelines from the paging total and shows the newest run', async () => {
      (getIngestionPipelines as jest.Mock).mockResolvedValue({
        data: [pipelineRun(100), pipeline(), pipelineRun(300)],
        paging: { total: 72 },
      });

      const result = await DATABASE_SERVICE.liveFacts?.[0].load(
        service,
        'snowflake_prod',
        t
      );

      expect(getIngestionPipelines).toHaveBeenCalledWith({
        arrQueryFields: ['pipelineStatuses'],
        serviceFilter: 'snowflake_prod',
        serviceType: EntityType.DATABASE_SERVICE,
        include: 'non-deleted',
        limit: SERVICE_PIPELINE_LOOKUP_LIMIT,
      });
      expect(result?.pills).toEqual([
        {
          id: 'ingestion',
          label: 'label.ingestion',
          value: 'label.pipeline-count{"count":72}',
        },
        { id: 'last-run', label: 'label.last-run', value: new Date(300) },
      ]);
    });

    it('a service with no pipelines shows 0 and no Last run', async () => {
      (getIngestionPipelines as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });

      const result = await DATABASE_SERVICE.liveFacts?.[0].load(
        service,
        'snowflake_prod',
        t
      );

      expect(result?.pills?.map((pill) => pill.value)).toEqual([
        'label.pipeline-count{"count":0}',
        undefined,
      ]);
    });

    it('View more opens the service page; LLM and MCP services have none in OpenMetadata', () => {
      expect(DATABASE_SERVICE.viewMoreHref?.('snowflake_prod')).toBe(
        entityUtilClassBase.getEntityLink(
          EntityType.DATABASE_SERVICE,
          'snowflake_prod'
        )
      );
      expect(
        createServiceHoverCardConfig(EntityType.LLM_SERVICE).viewMoreHref?.(
          'openai'
        )
      ).toBeUndefined();
      expect(
        createServiceHoverCardConfig(EntityType.MCP_SERVICE).viewMoreHref?.(
          'github'
        )
      ).toBeUndefined();
    });
  });

  describe('database and schema', () => {
    it('database: Tier, Owner and the schema count from the paging total', async () => {
      const database = {
        name: 'ecommerce_db',
        owners: [OWNER],
        tags: [TIER],
      } as unknown as Database;
      (getDatabaseSchemas as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 6 },
      });

      const view = DATABASE_HOVER_CARD_CONFIG.toCard(
        database,
        'snowflake_prod.ecommerce_db',
        t
      );
      const result = await DATABASE_HOVER_CARD_CONFIG.liveFacts?.[0].load(
        database,
        'snowflake_prod.ecommerce_db',
        t
      );

      expect(view.path).toEqual(['snowflake_prod']);
      expect(pillValues(view)).toEqual({ tier: 'Tier1' });
      expect(view.rows.map((row) => row.id)).toEqual(['owners']);
      expect(getDatabaseSchemas).toHaveBeenCalledWith({
        databaseName: 'snowflake_prod.ecommerce_db',
        include: 'non-deleted',
        limit: 0,
      });
      expect(result?.pills).toEqual([
        { id: 'schemas', label: 'label.schema-plural', value: 6 },
      ]);
    });

    it('schema: the table count from the paging total', async () => {
      const schema = { name: 'shopify' } as unknown as DatabaseSchema;
      (getTableList as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 42 },
      });

      const result =
        await DATABASE_SCHEMA_HOVER_CARD_CONFIG.liveFacts?.[0].load(
          schema,
          'snowflake_prod.ecommerce_db.shopify',
          t
        );

      expect(getTableList).toHaveBeenCalledWith({
        databaseSchema: 'snowflake_prod.ecommerce_db.shopify',
        include: 'non-deleted',
        limit: 0,
      });
      expect(result?.pills).toEqual([
        { id: 'tables', label: 'label.table-plural', value: 42 },
      ]);
    });

    it('a soft-deleted database or schema counts the children deleted with it', async () => {
      (getDatabaseSchemas as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 3 },
      });
      (getTableList as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 9 },
      });

      const schemas = await DATABASE_HOVER_CARD_CONFIG.liveFacts?.[0].load(
        { name: 'ecommerce_db', deleted: true } as unknown as Database,
        'svc.ecommerce_db',
        t
      );
      const tables =
        await DATABASE_SCHEMA_HOVER_CARD_CONFIG.liveFacts?.[0].load(
          { name: 'shopify', deleted: true } as unknown as DatabaseSchema,
          'svc.ecommerce_db.shopify',
          t
        );

      expect(getDatabaseSchemas).toHaveBeenCalledWith({
        databaseName: 'svc.ecommerce_db',
        include: 'deleted',
        limit: 0,
      });
      expect(getTableList).toHaveBeenCalledWith({
        databaseSchema: 'svc.ecommerce_db.shopify',
        include: 'deleted',
        limit: 0,
      });
      expect(schemas?.pills?.[0].value).toBe(3);
      expect(tables?.pills?.[0].value).toBe(9);
    });

    it('database and schema fetch with the card fields, which the shared fetchers drop', async () => {
      await DATABASE_HOVER_CARD_CONFIG.fetch?.('svc.db', 'owners,tags');
      await DATABASE_SCHEMA_HOVER_CARD_CONFIG.fetch?.(
        'svc.db.schema',
        'owners,tags'
      );

      expect(getDatabaseDetailsByFQN).toHaveBeenCalledWith('svc.db', {
        fields: 'owners,tags',
        include: 'all',
      });
      expect(getDatabaseSchemaDetailsByFQN).toHaveBeenCalledWith(
        'svc.db.schema',
        { fields: 'owners,tags', include: 'all' }
      );
    });
  });

  describe('ingestion pipeline', () => {
    const FQN = 'snowflake_prod.snowflake_prod_metadata';
    const full = pipeline({
      airflowConfig: { scheduleInterval: '0 5 * * *' },
      enabled: true,
      deployed: true,
      ingestionRunner: RUNNER,
      service: { id: 's1', type: 'databaseService', name: 'snowflake_prod' },
      pipelineStatuses: [
        { pipelineState: PipelineState.Failed, timestamp: TESTED_AT },
      ],
    });

    it('names the zone its schedule stores', () => {
      const inKolkata = pipeline({
        ...full,
        airflowConfig: {
          scheduleInterval: '0 5 * * *',
          pipelineTimezone: 'Asia/Kolkata',
        },
      });

      expect(
        pillValues(
          INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(inKolkata, FQN, t)
        ).schedule
      ).toBe('cron(0 5 * * *) (UTC+05:30)');
    });

    it('fetches its latest runs beside cronstrue', async () => {
      (getIngestionPipelineByFqn as jest.Mock).mockResolvedValue(full);

      await expect(
        INGESTION_PIPELINE_HOVER_CARD_CONFIG.fetch?.(FQN, 'pipelineStatuses')
      ).resolves.toBe(full);
      expect(getIngestionPipelineByFqn).toHaveBeenCalledWith(FQN, {
        fields: 'pipelineStatuses',
      });
    });

    it('shows the last run, schedule, state, runner and its service; no Owner row', () => {
      const view = INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(full, FQN, t);

      expect(view.status).toEqual({
        status: 'error',
        label: 'label.last-run-failed',
        time: TESTED_AT,
      });
      expect(pillValues(view)).toEqual({
        schedule: 'cron(0 5 * * *) (UTC)',
        state:
          'label.state-and-deployment{"state":"label.enabled","deployment":"label.deployed-lowercase"}',
        runner: 'collate-runner-1',
      });
      expect(view.rows).toEqual([
        {
          kind: 'text',
          id: 'service',
          label: 'label.service',
          text: 'snowflake_prod',
        },
      ]);
    });

    it.each([
      [PipelineState.Success, 'success', 'label.last-run-succeeded'],
      [
        PipelineState.PartialSuccess,
        'warning',
        'label.last-run-partly-succeeded',
      ],
      [PipelineState.Running, 'brand', 'label.running'],
      [PipelineState.Queued, 'gray', 'label.queued'],
      [PipelineState.Stopped, 'gray', 'label.last-run-stopped'],
    ])('a %s run reads as %s', (pipelineState, status, label) => {
      const view = INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(
        pipelineRun(TESTED_AT, pipelineState),
        FQN,
        t
      );

      expect(view.status).toEqual({ status, label, time: TESTED_AT });
    });

    it('a disabled pipeline that is not deployed says so; an unknown deployment shows the state alone', () => {
      const notDeployed = INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(
        pipeline({ enabled: false, deployed: false }),
        FQN,
        t
      );
      const unknown = INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(
        pipeline({ enabled: true }),
        FQN,
        t
      );

      expect(pillValues(notDeployed).state).toBe(
        'label.state-and-deployment{"state":"label.disabled","deployment":"label.not-deployed-lowercase"}'
      );
      expect(pillValues(unknown).state).toBe('label.enabled');
    });

    it('with only a name: no status, no pill values, no rows', () => {
      const view = INGESTION_PIPELINE_HOVER_CARD_CONFIG.toCard(
        pipeline(),
        FQN,
        t
      );

      expect(view.status).toBeUndefined();
      expect(Object.values(pillValues(view))).toEqual([
        undefined,
        undefined,
        undefined,
      ]);
      expect(view.rows).toEqual([]);
    });

    it('offers no View more: its page needs the kind of service, which the FQN does not carry', () => {
      expect(INGESTION_PIPELINE_HOVER_CARD_CONFIG.viewMoreHref?.(FQN)).toBe(
        undefined
      );
    });
  });
});
