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
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { LearningResource } from '../../../generated/entity/learning/learningResource';
import {
  DataQualityDimension,
  ProviderType,
} from '../../../generated/tests/dataQualityDimension';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { worker } from '../msw';

export const header = () => page.getByTestId('profile-content-header');

export const card = (id: string) =>
  page.getByTestId(`platform-settings-card-${id}`);

/** A form field rendered by core `FormFields`: the test id is on its wrapper. */
export const fieldInput = (testId: string) =>
  page.getByTestId(testId).getByCSS('input');

export const fillField = (testId: string, value: string) =>
  userEvent.fill(fieldInput(testId), value);

/** Opens a core Select by its wrapper test id and picks an option. */
export const chooseOption = async (testId: string, option: string) => {
  await userEvent.click(page.getByTestId(testId).getByRole('button'));
  const item = page.getByRole('option', { name: option, exact: true });
  await expect.element(item).toBeVisible();
  await userEvent.click(item);
};

/** The server's seeded search settings for tables, trimmed to what the pages read. */
export const SEARCH_SETTINGS = {
  globalSettings: {
    enableAccessControl: false,
    enableColumnIndexing: true,
    maxAggregateSize: 10000,
    maxResultHits: 10000,
    maxAnalyzedOffset: 1000,
    aggregations: [],
    highlightFields: ['name', 'displayName', 'description'],
    termBoosts: [],
    fieldValueBoosts: [],
  },
  assetTypeConfigurations: [
    {
      assetType: 'table',
      searchFields: [
        { field: 'displayName.keyword', boost: 20, matchType: 'exact' },
        { field: 'name.keyword', boost: 20, matchType: 'exact' },
        { field: 'name', boost: 10, matchType: 'phrase' },
        { field: 'description', boost: 2, matchType: 'standard' },
      ],
      aggregations: [],
      scoreMode: 'sum',
      boostMode: 'multiply',
      highlightFields: ['name', 'description', 'displayName'],
      fieldValueBoosts: [
        {
          field: 'usageSummary.monthlyStats.count',
          factor: 0.000025,
          modifier: 'log1p',
          missing: 0,
        },
        {
          field: 'usageSummary.monthlyStats.percentileRank',
          factor: 0.0025,
          modifier: 'none',
          missing: 0,
        },
      ],
      matchTypeBoostMultipliers: {
        exactMatchMultiplier: 2,
        phraseMatchMultiplier: 1.5,
        fuzzyMatchMultiplier: 1,
      },
    },
  ],
  defaultConfiguration: {
    assetType: 'default',
    searchFields: [{ field: 'name', boost: 10, matchType: 'phrase' }],
    scoreMode: 'sum',
    boostMode: 'multiply',
    ranking: {
      enabled: true,
      algorithm: 'nameFirstLexicalThenSignals',
      stages: [
        {
          name: 'exactName',
          purpose: 'Exact identity match on name or displayName.',
          fields: ['displayName.keyword', 'name.keyword'],
          matchType: 'exact',
          weight: 100,
        },
        {
          name: 'phraseName',
          purpose: 'Exact phrase identity match on analyzed name fields.',
          fields: ['displayName', 'name'],
          matchType: 'phrase',
          weight: 70,
        },
      ],
      stopWords: [],
      disMaxTieBreaker: 0.05,
      signals: {
        purpose: 'Break ties between similarly relevant results.',
        boostMode: 'sum',
        scoreMode: 'sum',
        maxBoost: 2,
        fields: ['tier.tagFQN', 'totalVotes'],
      },
    },
  },
  allowedFields: [
    {
      entityType: 'table',
      fields: [
        { name: 'displayName.keyword', description: 'Exact display name' },
        { name: 'name.keyword', description: 'Exact name' },
        { name: 'name', description: 'Name' },
        { name: 'description', description: 'Description' },
      ],
    },
  ],
  allowedFieldValueBoosts: [],
};

/**
 * Data quality dimensions as the server keeps them: a list, POST creates
 * (409 on a taken name), PATCH applies the JSON patch, DELETE removes.
 */
export const serveDimensions = (initial: DataQualityDimension[]) => {
  const store = { dimensions: [...initial], patches: [] as Operation[][] };
  worker.use(
    http.get('/api/v1/dataQuality/dimensions', () =>
      HttpResponse.json({
        data: store.dimensions,
        paging: { total: store.dimensions.length },
      })
    ),
    http.get('/api/v1/dataQuality/dimensions/testCaseCounts', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/dataQuality/dimensions/testDefinitionCounts', () =>
      HttpResponse.json({})
    ),
    http.post('/api/v1/dataQuality/dimensions', async ({ request }) => {
      const body = (await request.json()) as DataQualityDimension;
      if (store.dimensions.some(({ name }) => name === body.name)) {
        return HttpResponse.json(
          { code: 409, message: `Entity already exists for name ${body.name}` },
          { status: 409 }
        );
      }
      const created: DataQualityDimension = {
        ...body,
        id: `dimension-${store.dimensions.length + 1}`,
        fullyQualifiedName: body.name,
        provider: ProviderType.User,
        version: 0.1,
      };
      store.dimensions.push(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch(
      '/api/v1/dataQuality/dimensions/:id',
      async ({ params, request }) => {
        const ops = (await request.json()) as Operation[];
        store.patches.push(ops);
        const index = store.dimensions.findIndex(({ id }) => id === params.id);
        if (index === -1) {
          return HttpResponse.json(
            {
              code: 404,
              message: `dataQualityDimension instance for ${params.id} not found`,
            },
            { status: 404 }
          );
        }
        store.dimensions[index] = applyPatch(
          structuredClone(store.dimensions[index]),
          ops
        ).newDocument;

        return HttpResponse.json(store.dimensions[index]);
      }
    ),
    http.delete('/api/v1/dataQuality/dimensions/:id', ({ params }) => {
      const removed = store.dimensions.find(({ id }) => id === params.id);
      store.dimensions = store.dimensions.filter(({ id }) => id !== params.id);

      return HttpResponse.json(removed);
    })
  );

  return store;
};

/**
 * Learning resources as the server keeps them: the list filters by `search`
 * on name and display name, POST creates, PUT updates by name, DELETE removes.
 */
export const serveLearningResources = () => {
  const store = {
    resources: [] as LearningResource[],
    creates: [] as LearningResource[],
    updates: [] as LearningResource[],
    deletes: [] as string[],
    /** The `search` of each list request, in order. */
    searches: [] as (string | null)[],
  };
  worker.use(
    http.get('/api/v1/learning/resources', ({ request }) => {
      const rawSearch = new URL(request.url).searchParams.get('search');
      store.searches.push(rawSearch);
      const search = rawSearch?.toLowerCase();
      const data = store.resources.filter(
        ({ name, displayName }) =>
          !search ||
          name.toLowerCase().includes(search) ||
          displayName?.toLowerCase().includes(search)
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/learning/resources/:id', ({ params }) => {
      const found = store.resources.find(({ id }) => id === params.id);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json(
            {
              code: 404,
              message: `learningResource instance for ${params.id} not found`,
            },
            { status: 404 }
          );
    }),
    http.post('/api/v1/learning/resources', async ({ request }) => {
      const body = (await request.json()) as LearningResource;
      store.creates.push(body);
      const created = {
        ...body,
        id: `resource-${store.creates.length}`,
        fullyQualifiedName: body.name,
      };
      store.resources.push(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.put('/api/v1/learning/resources', async ({ request }) => {
      const body = (await request.json()) as LearningResource;
      store.updates.push(body);
      const index = store.resources.findIndex(({ name }) => name === body.name);
      // createOrUpdate: an unknown name is created, as the server does.
      if (index === -1) {
        const created = {
          ...body,
          id: `resource-${store.resources.length + 1}`,
          fullyQualifiedName: body.name,
        };
        store.resources.push(created);

        return HttpResponse.json(created, { status: 201 });
      }
      store.resources[index] = { ...store.resources[index], ...body };

      return HttpResponse.json(store.resources[index]);
    }),
    http.delete('/api/v1/learning/resources/:id', ({ params }) => {
      store.deletes.push(String(params.id));
      store.resources = store.resources.filter(({ id }) => id !== params.id);

      return HttpResponse.json({});
    })
  );

  return store;
};

export interface SettingSourceFixture {
  configType: string;
  source: 'AUTO' | 'ENV' | 'DB';
  sourceVariable?: string;
  editable: boolean;
  managedPaths?: string[];
  overriddenFields?: { path: string; envVariable?: string }[];
}

/**
 * Where each setting's values come from. Adopting the deployment values of
 * a setting clears its overridden fields, as the server does.
 */
export const serveSettingsSource = (settings: SettingSourceFixture[]) => {
  let current = settings;
  const adopts: { configType: string; paths?: string[] }[] = [];
  worker.use(
    http.get('/api/v1/system/settings/source', () =>
      HttpResponse.json({ settings: current })
    ),
    http.post(
      '/api/v1/system/settings/source/:configType/adopt',
      async ({ params, request }) => {
        const configType = String(params.configType);
        const body = (await request.json()) as { paths?: string[] };
        adopts.push({ configType, ...body });
        current = current.map((setting) =>
          setting.configType === configType
            ? { ...setting, overriddenFields: [] }
            : setting
        );

        return HttpResponse.json(
          current.find((setting) => setting.configType === configType)
        );
      }
    )
  );

  return adopts;
};

/** No setting is owned by the deployment configuration. */
export const serveNoSettingsSource = () => serveSettingsSource([]);
