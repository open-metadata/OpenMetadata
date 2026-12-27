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
 * The glossary and term version pages: what the version button opens, the
 * diff of each changed field (description, tags, owners, reviewers, synonyms,
 * references, related terms), moving between versions and closing the
 * history. That a write bumps the version and records the change is
 * GlossaryResourceIT's and the GlossaryTerm*IT classes' job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { ChangeDescription } from '../../../generated/entity/type';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, waitForTerms } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Version_Glossary', 21);

const userRef = (name: string, i: number) => ({
  id: uid('5d1e7a3b', i),
  type: 'user',
  name,
  displayName: name,
  fullyQualifiedName: name,
});
const OWNER = userRef('version_owner', 1);
const REVIEWER = userRef('version_reviewer', 2);

const TAGS = ['PersonalData.SpecialCategory', 'PII.Sensitive'].map(
  (tagFQN) => ({ tagFQN, source: 'Classification', labelType: 'Manual' })
);

/** The change a version records, shaped like the server's `changeDescription`. */
const changeOf = (
  previousVersion: number,
  added: Record<string, unknown>,
  updated: Record<string, [string, string]> = {}
): ChangeDescription =>
  ({
    previousVersion,
    fieldsAdded: Object.entries(added).map(([name, value]) => ({
      name,
      newValue: JSON.stringify(value),
    })),
    fieldsUpdated: Object.entries(updated).map(
      ([name, [oldValue, newValue]]) => ({ name, oldValue, newValue })
    ),
    fieldsDeleted: [],
  } as ChangeDescription);

const GLOSSARY_V1 = { ...GLOSSARY, version: 0.1, description: 'First' };
const GLOSSARY_V2: Glossary = {
  ...GLOSSARY,
  version: 0.2,
  description: 'Description for newly added glossary',
  tags: TAGS as Glossary['tags'],
  owners: [OWNER],
  reviewers: [REVIEWER],
  changeDescription: changeOf(
    0.1,
    { tags: TAGS, owners: [OWNER], reviewers: [REVIEWER] },
    { description: ['First', 'Description for newly added glossary'] }
  ),
};

const termOf = (name: string, i: number): GlossaryTerm => ({
  id: uid('7c2e3fa0', i),
  name,
  displayName: name,
  fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.${name}`,
  description: `Term ${name}`,
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
});
// serveGlossaryPage numbers its terms the same way, so ids match its tree.
const TERM1 = termOf('PW_Version_Term1', 1);
const TERM2_V1 = { ...termOf('PW_Version_Term2', 2), version: 0.1 };
const RELATED = {
  relationType: 'relatedTo',
  term: {
    id: TERM1.id,
    type: 'glossaryTerm',
    name: TERM1.name,
    displayName: TERM1.displayName,
    fullyQualifiedName: TERM1.fullyQualifiedName,
  },
};
const REFERENCE = { name: 'reference1', endpoint: 'https://example.com' };
const TERM2_V2: GlossaryTerm = {
  ...TERM2_V1,
  version: 0.2,
  description: 'Description for newly added glossaryTerm',
  synonyms: ['test-synonym'],
  references: [REFERENCE],
  relatedTerms: [RELATED],
  tags: TAGS as GlossaryTerm['tags'],
  owners: [OWNER],
  reviewers: [REVIEWER],
  changeDescription: changeOf(
    0.1,
    {
      synonyms: ['test-synonym'],
      references: [REFERENCE],
      relatedTerms: [RELATED],
      tags: TAGS,
      owners: [OWNER],
      reviewers: [REVIEWER],
    },
    {
      description: [
        TERM2_V1.description ?? '',
        'Description for newly added glossaryTerm',
      ],
    }
  ),
};

/**
 * The version history at `/api/v1/<endpoint>/:id/versions`, newest first as
 * EntityRepository.listVersions returns it, and each version by number.
 * Returns the version numbers the page fetched, in order.
 */
const serveVersions = (
  endpoint: 'glossaries' | 'glossaryTerms',
  versions: (Glossary | GlossaryTerm)[]
) => {
  const fetched: string[] = [];
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType: endpoint === 'glossaries' ? 'glossary' : 'glossaryTerm',
        versions: versions.map((v) => JSON.stringify(v)),
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, ({ params }) => {
      fetched.push(String(params.version));

      return HttpResponse.json(
        versions.find((v) => String(v.version) === params.version)
      );
    })
  );

  return fetched;
};

const TERMS = [{ name: TERM1.name }, { name: TERM2_V1.name }];

const openGlossaryHistory = async () => {
  serveGlossaryPage([{ glossary: GLOSSARY_V2, terms: TERMS }]);
  serveEntity('glossaries', GLOSSARY_V2);
  const fetched = serveVersions('glossaries', [GLOSSARY_V2, GLOSSARY_V1]);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await waitForTerms(TERM1.name);
  const button = page.getByTestId('version-button');

  await expect.element(button).toHaveTextContent('0.2');

  await userEvent.click(button);

  await expect
    .element(page.getByTestId('versions-list-container'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await networkIdle();

  return fetched;
};

const openTermHistory = async () => {
  serveGlossaryPage([{ glossary: GLOSSARY, terms: TERMS }]);
  serveEntity('glossaryTerms', TERM2_V2);
  const fetched = serveVersions('glossaryTerms', [TERM2_V2, TERM2_V1]);
  await renderApp(`/glossary/${TERM2_V2.fullyQualifiedName}`);
  const button = page.getByTestId('version-button');

  await expect
    .element(button, { timeout: scaled(60_000) })
    .toHaveTextContent('0.2');

  await userEvent.click(button);

  await expect
    .element(page.getByTestId('versions-list-container'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await networkIdle();

  return fetched;
};

const descriptionDiff = () =>
  page
    .getByTestId('asset-description-container')
    .getByTestId('markdown-parser')
    .getByText('Description', { exact: false })
    .first();

describe('Glossary version page', suiteTimeout(150_000), () => {
  test('the version button opens the latest version with its description, tags, owner and reviewer diffs', async () => {
    const fetched = await openGlossaryHistory();

    expect(currentUrl()).toContain(`/glossary/${GLOSSARY.id}/versions/0.2`);
    expect(fetched).toEqual(['0.2']);

    await expect.element(descriptionDiff()).toBeVisible();
    await expect
      .element(page.getByTestId('tag-PersonalData.SpecialCategory'))
      .toBeVisible();
    await expect.element(page.getByTestId('tag-PII.Sensitive')).toBeVisible();
    await expect
      .element(
        page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId('diff-added')
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('glossary-reviewer').getByTestId('diff-added'))
      .toBeVisible();
  });

  test('picking an earlier version in the history shows that version', async () => {
    const fetched = await openGlossaryHistory();

    await userEvent.click(page.getByTestId('version-entry-v0.1'));

    await expect
      .poll(currentUrl)
      .toContain(`/glossary/${GLOSSARY.id}/versions/0.1`);
    // 0.2's description diff also shows the removed 'First', so wait for the
    // 0.1 fetch and for the diff to go before trusting the text.
    await expect.poll(() => fetched).toEqual(['0.2', '0.1']);
    await expect.element(descriptionDiff()).not.toBeInTheDocument();
    await expect
      .element(
        page.getByTestId('asset-description-container').getByText('First')
      )
      .toBeVisible();
  });

  test('closing the history returns to the current glossary', async () => {
    await openGlossaryHistory();

    await userEvent.click(
      page.getByTestId('versions-list-container').getByRole('button', {
        name: 'Close',
      })
    );

    await expect
      .element(page.getByTestId('versions-list-container'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(GLOSSARY.displayName ?? '');

    expect(currentUrl()).toContain(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    expect(currentUrl()).not.toContain('/versions/');
    await expect
      .element(page.getByTestId('version-button'))
      .toHaveTextContent('0.2');
  });
});

describe('Glossary term version page', suiteTimeout(150_000), () => {
  test('the version button opens the latest version with its description, tags, owner and reviewer diffs', async () => {
    const fetched = await openTermHistory();

    expect(currentUrl()).toContain(
      `/glossary-term/${TERM2_V2.id}/versions/0.2`
    );
    expect(fetched).toEqual(['0.2']);

    await expect.element(descriptionDiff()).toBeVisible();
    await expect
      .element(page.getByTestId('tag-PersonalData.SpecialCategory'))
      .toBeVisible();
    await expect.element(page.getByTestId('tag-PII.Sensitive')).toBeVisible();
    await expect
      .element(
        page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId('diff-added')
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('glossary-reviewer').getByTestId('diff-added'))
      .toBeVisible();
  });

  test('an added synonym is marked added', async () => {
    await openTermHistory();

    await expect
      .element(page.getByCSS('[data-testid="test-synonym"][data-diff="added"]'))
      .toBeVisible();
  });

  test('an added reference is marked added', async () => {
    await openTermHistory();

    await expect
      .element(
        page.getByCSS(
          '[data-testid="reference-link-reference1"][data-diff="added"]'
        )
      )
      .toBeVisible();
  });

  test('an added related term is marked added', async () => {
    await openTermHistory();

    await expect
      .element(page.getByCSS(`[data-testid="${TERM1.name}"].diff-added`))
      .toBeVisible();
  });
});
