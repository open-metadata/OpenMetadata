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

/**
 * The asset summary panel a glossary term's Assets tab opens, ported from
 * playwright/e2e/Pages/GlossaryTermRightPanel.spec.ts: the same panel Explore
 * shows (exploreRightPanel.contract.tsx), opened from a table card in the tab
 * instead. Each edit asserts the PATCH the panel sent and what it shows.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import {
  editDescription,
  editDomain,
  editGlossaryTerm,
  editOwners,
  editTag,
  editTier,
  forgetPermissions,
  OpenPanel,
  PanelEntity,
  PANEL_ENTITIES,
  selectHit,
  serveLineageTab,
  visitTabs,
} from '../explore-right-panel/exploreRightPanel.contract';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { GLOSSARY, GLOSSARY_TERMS } from '../fixtures/glossary';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveGlossaryPage } from './glossaryPage';

const TABLE = PANEL_ENTITIES.Table;
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Term_1`;

/**
 * A term whose Assets tab lists one table, and everything the panel reads;
 * opens the tab and selects the table's card.
 */
const openFromAssetsTab = async (): Promise<OpenPanel> => {
  forgetPermissions();
  serveGlossaryPage([
    {
      glossary: GLOSSARY,
      terms: [{ name: 'PW_Term_1' }, { name: 'PW_Term_2' }],
    },
  ]);
  const entity = TABLE.make();
  const hit = { ...entity, entityType: TABLE.entityType };
  // `all` is the Assets tab's index; the pickers search their own.
  const searches = servePickers({ all: [hit], table: [hit] });
  const server = serveEntity<PanelEntity>(TABLE.endpoint, entity);
  const columnSearches = TABLE.serveSchema() ?? [];
  serveEntityType(TABLE.entityType, [customProperty('string', 'cp-string')]);
  const lineage = serveLineageTab(hit);
  worker.use(
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  await renderApp(`/glossary/${TERM_FQN}/assets`);

  // The term page asks for its asset count 500ms after load and the new count
  // makes the tab search again under the click; networkIdle can't see a timer.
  await expect
    .poll(
      () =>
        searches.some(
          (params) =>
            params.get('index') === 'all' && params.get('size') === '0'
        ),
      { timeout: scaled(10_000) }
    )
    .toBe(true);

  await networkIdle();
  await selectHit(entity.fullyQualifiedName ?? '', entity.name);

  return {
    server,
    searches,
    columnSearches,
    lineage,
    reopen: () => Promise.resolve(),
  };
};

describe(
  'Asset panel opened from a glossary term’s Assets tab',
  suiteTimeout(150_000),
  () => {
    test('shows the table with its name link, its tabs and what each one holds', async () => {
      const opened = await openFromAssetsTab();

      await visitTabs(TABLE, opened);
    });

    test('edits description, tags, tier, owner, domain and glossary term from the overview', async () => {
      const { server } = await openFromAssetsTab();

      await editDescription(server, 'Glossary term asset description');
      await editTag(
        server,
        PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
        true
      );
      await editTier(server, 'Tier.Tier1');
      await editOwners(server, [USERS[0]]);
      await editDomain(server, DOMAINS[0], true);
      await editGlossaryTerm(server, GLOSSARY_TERMS[1], true);
    });
  }
);
