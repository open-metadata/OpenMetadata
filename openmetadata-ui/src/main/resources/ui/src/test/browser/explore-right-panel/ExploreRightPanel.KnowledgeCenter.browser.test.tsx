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
 * playwright/e2e/Pages/ExplorePageRightPanel_KnowledgeCenter.spec.ts, tests
 * 1–8 and 12–22: a knowledge page opened from Explore's Context Center tab
 * shows only the Overview tab; an admin edits and removes its description,
 * tags, glossary term and owner there; a Data Steward and a Data Consumer edit
 * what their roles allow; nobody gets a tier, domain or data product control,
 * since the panel's knowledge page layout has none. Tests 9–11 (deleted user,
 * tag or glossary term in the pickers) are API behaviour, covered by Java ITs.
 *
 * Does not call `describeExploreRightPanel`: its tier and domain edits do not
 * apply to pages.
 */
import { describe, expect, test } from 'vitest';
import { USERS } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { ADMIN, DATA_CONSUMER, DATA_STEWARD } from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';
import {
  editDescription,
  editGlossaryTerm,
  editOwners,
  editTag,
  expectEditControls,
  openPanel,
  panel,
  PanelConfig,
  PanelEntity,
  PANEL_ENTITIES,
  section,
  tagChip,
  visitTabs,
} from './exploreRightPanel.contract';

const config: PanelConfig = PANEL_ENTITIES.KnowledgeCenter;
const TAG_1 = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
const TAG_2 = PII_NONE.fullyQualifiedName ?? '';
const TERM = GLOSSARY_TERMS[0];
const termChip = () =>
  panel()
    .getByTestId('glossary-container')
    .getByTestId(`tag-${TERM.fullyQualifiedName}`);

/**
 * A page already in a domain: an asset's panel would then offer data
 * products, so their absence here is the page layout's doing.
 */
const pageInDomain = (): PanelEntity => ({
  ...config.make(),
  domains: [
    {
      id: DOMAINS[0].id,
      type: 'domain',
      name: DOMAINS[0].name,
      fullyQualifiedName: DOMAINS[0].fullyQualifiedName,
    },
  ],
});

/** Every `/api` path the page requests while `run` runs, with its query. */
const recordRequests = async (run: () => Promise<void>) => {
  const urls: URL[] = [];
  const record = ({ request }: { request: Request }) => {
    urls.push(new URL(request.url));
  };
  worker.events.on('request:start', record);
  try {
    await run();
  } finally {
    worker.events.removeListener('request:start', record);
  }

  return urls;
};

describe(
  'Knowledge page in the Explore right panel',
  suiteTimeout(150_000),
  () => {
    test('shows only the Overview tab: description, owners, tags and glossary terms, and no tier, domain or data product control for an admin', async () => {
      const requests = await recordRequests(async () => {
        const opened = await openPanel(config, ADMIN, pageInDomain());

        await expectEditControls([
          'description',
          'owners',
          'tags',
          'glossaryTerms',
        ]);
        await visitTabs(config, opened);
      });
      const fqn = config.make().fullyQualifiedName;
      const pageReads = requests.filter(
        (url) => url.pathname === `/api/v1/contextCenter/pages/name/${fqn}`
      );

      // The panel reads the page by name and, having no custom properties tab
      // for pages, never asks for the page type.
      expect(pageReads.length).toBeGreaterThan(0);
      expect(
        requests.filter((url) =>
          url.pathname.startsWith('/api/v1/metadata/types/name/page')
        )
      ).toEqual([]);
    });

    test('an admin edits, then removes, the description, two tags, a glossary term and an owner; reopened, the panel shows what the server holds', async () => {
      const opened = await openPanel(config);
      const { server } = opened;

      await editDescription(server, 'Knowledge page description');
      await editTag(server, TAG_1, true);
      await editTag(server, TAG_2, true);

      await expect.element(tagChip(TAG_1)).toBeVisible();

      await editGlossaryTerm(server, TERM, true);
      await editOwners(server, [USERS[0]]);

      await opened.reopen();

      await expect
        .element(section('description-section'))
        .toHaveTextContent('Knowledge page description');
      await expect.element(tagChip(TAG_1)).toBeVisible();
      await expect.element(tagChip(TAG_2)).toBeVisible();
      await expect.element(termChip()).toBeVisible();
      await expect
        .element(section('owners-section').getByTestId(USERS[0].displayName))
        .toBeVisible();

      await editTag(server, TAG_2, false);
      await editTag(server, TAG_1, false);
      await editGlossaryTerm(server, TERM, false);
      await editOwners(server, []);
      await editDescription(server, '');

      await opened.reopen();

      await expect
        .element(section('tags-section'))
        .toHaveTextContent('No Tags assigned');
      await expect
        .element(section('glossary-terms-section'))
        .toHaveTextContent('No Glossary Terms assigned');
      await expect.element(termChip()).not.toBeInTheDocument();
      await expect
        .element(section('owners-section').getByTestId(USERS[0].displayName))
        .not.toBeInTheDocument();
      await expect
        .element(section('description-section'))
        .toHaveTextContent('No description added');
      expect(server.current()).toMatchObject({
        description: '',
        tags: [],
        owners: [],
      });
    });

    test('a Data Steward edits the description, owners, tags and glossary terms, and gets no domain, data product or tier control', async () => {
      const { server } = await openPanel(config, DATA_STEWARD, pageInDomain());

      await expectEditControls([
        'description',
        'owners',
        'tags',
        'glossaryTerms',
      ]);

      await editDescription(server, 'Data Steward description');
      await editOwners(server, [USERS[0]]);
      await editTag(server, TAG_1, true);
      await editGlossaryTerm(server, TERM, true);
    });

    // The persona's seeded noOwner() grant (DATA_CONSUMER.ifNoOwnerOn) does not
    // list `page`, so with that policy the panel offers no owner control.
    test('a Data Consumer whose seeded policy does not list page edits the description, tags and glossary terms, and gets no owner, domain, data product or tier control', async () => {
      const { server } = await openPanel(config, DATA_CONSUMER, pageInDomain());

      await expectEditControls(['description', 'tags', 'glossaryTerms']);

      await editDescription(server, 'Data Consumer description');
      await editTag(server, TAG_1, true);
      await editGlossaryTerm(server, TERM, true);
    });
  }
);
