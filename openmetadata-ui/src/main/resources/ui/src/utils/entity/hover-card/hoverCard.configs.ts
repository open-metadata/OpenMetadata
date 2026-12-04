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
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import type { Column, Table } from '../../../generated/entity/data/table';
import { Include } from '../../../generated/type/include';
import {
  getColumnByFQN,
  getLatestTableProfileByFqn,
} from '../../../rest/tableAPI';
import { getListTestCaseIncidentStatusFromSearch } from '../../../rest/incidentManagerAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import type { HoverCardConfig } from './hoverCard.types';
import {
  getColumnHoverCardView,
  getIncidentStripFact,
  getTableHoverCardView,
  getTableProfileFact,
  getTestSummaryFact,
} from './hoverCard.utils';

// Enough to find the most severe open incident on a table's test cases.
const INCIDENT_LOOKUP_LIMIT = 50;

export const TABLE_HOVER_CARD_CONFIG: HoverCardConfig<Table> = {
  family: 'data',
  fields: [
    TabSpecificField.OWNERS,
    TabSpecificField.TAGS,
    TabSpecificField.DOMAINS,
    TabSpecificField.TESTSUITE,
  ].join(','),
  toCard: (table, fqn, t) =>
    getTableHoverCardView(table, fqn, t, EntityType.TABLE),
  liveFacts: [
    {
      id: 'tests',
      pills: () => [],
      load: (table, _fqn, t) =>
        table.testSuite?.id
          ? getTestCaseExecutionSummary(table.testSuite.id).then((summary) =>
              getTestSummaryFact(summary, t)
            )
          : null,
    },
    {
      // The latest status of each test case's incident; the strip shows the
      // most severe one still open. Only a table with tests can have one.
      id: 'incidents',
      pills: () => [],
      load: (table, fqn, t) =>
        table.testSuite?.id
          ? getListTestCaseIncidentStatusFromSearch({
              latest: true,
              originEntityFQN: fqn,
              limit: INCIDENT_LOOKUP_LIMIT,
            }).then((response) => getIncidentStripFact(response.data, t))
          : null,
    },
    {
      id: 'profile',
      pills: (t) => [
        { id: 'rows', label: t('label.row-plural') },
        { id: 'columns', label: t('label.column-plural') },
        { id: 'last-profiled', label: t('label.last-profiled') },
      ],
      load: (_table, fqn, t) =>
        getLatestTableProfileByFqn(fqn).then((profiled) =>
          getTableProfileFact(profiled, t)
        ),
    },
  ],
};

export const COLUMN_HOVER_CARD_CONFIG: HoverCardConfig<Column> = {
  family: 'data',
  fields: [TabSpecificField.TAGS, TabSpecificField.PROFILE].join(','),
  fetch: (fqn, fields) =>
    getColumnByFQN(fqn, {
      entityType: EntityType.TABLE,
      fields,
      include: Include.All,
    }),
  toCard: (column, fqn, t) =>
    getColumnHoverCardView(column, fqn, t, EntityType.TABLE_COLUMN),
};

/**
 * The hover-card configs OpenMetadata ships. `EntityUtilClassBase.getHoverCardConfig`
 * reads this; Collate registers its own types by overriding that method.
 * Each key holds the config for its own type, so widening the entity to
 * `unknown` is safe: a config only ever receives its own type's entity.
 */
export const HOVER_CARD_CONFIGS: Partial<Record<string, HoverCardConfig>> = {
  [EntityType.TABLE]: TABLE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TABLE_COLUMN]: COLUMN_HOVER_CARD_CONFIG as HoverCardConfig,
};
