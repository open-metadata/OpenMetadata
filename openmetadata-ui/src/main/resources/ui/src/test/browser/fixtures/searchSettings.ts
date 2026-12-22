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
import { http, HttpResponse } from 'msw';
import { PreviewSearchRequest } from '../../../generated/api/search/previewSearchRequest';
import { SearchSettings } from '../../../generated/configuration/searchSettings';
import { worker } from '../msw';
import { SEARCH_SETTINGS } from '../settings/platformSettings';
import { serveSetting } from '../settings/settingsModal';

const BASE = SEARCH_SETTINGS as SearchSettings;
const [TABLE] = BASE.assetTypeConfigurations ?? [];

/**
 * The seeded search settings the search settings pages read: the shared
 * fixture plus the server's prefix and close-name ranking stages, a column
 * asset config, field-value boost candidates and the `highlight` flag the
 * server derives from the index mapping (analyzed text fields only).
 */
export const SEARCH_SETTINGS_DEFAULTS = {
  ...BASE,
  assetTypeConfigurations: [
    {
      ...TABLE,
      searchFields: [
        ...(TABLE.searchFields ?? []),
        { field: 'name.ngram', boost: 1, matchType: 'fuzzy' },
      ],
    },
    {
      assetType: 'tableColumn',
      searchFields: [
        { field: 'name', boost: 10, matchType: 'phrase' },
        { field: 'description', boost: 2, matchType: 'standard' },
      ],
      highlightFields: ['description'],
      aggregations: [],
      termBoosts: [],
      fieldValueBoosts: [],
      scoreMode: 'sum',
      boostMode: 'multiply',
    },
  ],
  defaultConfiguration: {
    ...BASE.defaultConfiguration,
    ranking: {
      ...BASE.defaultConfiguration?.ranking,
      stages: [
        ...(BASE.defaultConfiguration?.ranking?.stages ?? []),
        {
          name: 'prefixName',
          purpose: 'Prefix match on the analyzed name fields.',
          fields: ['displayName', 'name'],
          matchType: 'prefix',
          weight: 55,
          minimumShouldMatch: '2<70%',
        },
        {
          name: 'closeName',
          purpose:
            "Close identity match after removing weak query words such as 'in' or 'of'.",
          fields: ['displayName', 'name'],
          matchType: 'tokenCoverage',
          weight: 40,
          minimumShouldMatch: '2<70%',
        },
      ],
    },
  },
  allowedFields: [
    {
      entityType: 'table',
      fields: [
        {
          name: 'displayName.keyword',
          description: 'Exact display name',
          highlight: false,
        },
        { name: 'name.keyword', description: 'Exact name', highlight: false },
        { name: 'name', description: 'Name', highlight: true },
        { name: 'name.ngram', description: 'Partial name', highlight: true },
        { name: 'description', description: 'Description', highlight: true },
      ],
    },
    {
      entityType: 'tableColumn',
      fields: [
        { name: 'name', description: 'Column name', highlight: true },
        {
          name: 'description',
          description: 'Column description',
          highlight: true,
        },
      ],
    },
  ],
  allowedFieldValueBoosts: [
    {
      entityType: 'default',
      fields: [
        { name: 'totalVotes', description: 'Total number of votes' },
        { name: 'usageSummary.weeklyStats.count', description: 'Weekly usage' },
      ],
    },
  ],
} as SearchSettings & Record<string, unknown>;

/** One `/search/preview` hit, as Elasticsearch returns it. */
export interface PreviewHit {
  _index: string;
  _id: string;
  _score?: number;
  _source: Record<string, unknown>;
  matched_queries?: string[];
  _explanation?: Record<string, unknown>;
}

export interface ServeSearchSettingsOptions {
  /** The hits a preview answers with; none by default. */
  hits?: (body: PreviewSearchRequest) => PreviewHit[];
  /** Holds a preview's answer until the returned promise settles. */
  hold?: (body: PreviewSearchRequest) => Promise<unknown> | undefined;
}

/**
 * Search settings as the server keeps them: GET serves the stored value, PUT
 * replaces it, reset restores the defaults and answers them unwrapped (as
 * `SystemResource#resetSettingToDefault` does). Preview bodies are recorded,
 * and `answered` counts the previews the page has been sent an answer for.
 */
export const serveSearchSettings = ({
  hits = () => [],
  hold,
}: ServeSearchSettingsOptions = {}) => {
  const setting = serveSetting(
    'searchSettings',
    structuredClone(SEARCH_SETTINGS_DEFAULTS)
  );
  const state = {
    setting,
    resets: 0,
    previews: [] as PreviewSearchRequest[],
    answered: 0,
  };

  worker.use(
    http.put('/api/v1/system/settings/reset/searchSettings', () => {
      state.resets += 1;
      setting.value = structuredClone(SEARCH_SETTINGS_DEFAULTS);

      return HttpResponse.json(setting.value);
    }),
    http.post('/api/v1/search/preview', async ({ request }) => {
      const body = (await request.json()) as PreviewSearchRequest;
      state.previews.push(body);
      await hold?.(body);
      const found = hits(body);
      state.answered += 1;

      return HttpResponse.json({
        took: 1,
        timed_out: false,
        hits: {
          total: { relation: 'eq', value: found.length },
          max_score: found.length ? 1 : null,
          hits: found,
        },
        aggregations: {},
      });
    }),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    )
  );

  return state;
};

/** The search settings of one asset type in a preview body or saved config. */
export const assetConfig = (
  settings: SearchSettings | undefined,
  assetType: string
) =>
  settings?.assetTypeConfigurations?.find(
    (config) => config.assetType === assetType
  );

/** The boost a preview body or saved config gives `field` of `assetType`. */
export const fieldBoost = (
  settings: SearchSettings | undefined,
  assetType: string,
  field: string
) =>
  assetConfig(settings, assetType)?.searchFields?.find(
    (searchField) => searchField.field === field
  )?.boost;
