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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Classification } from '../../../generated/entity/classification/classification';
import { ProviderType } from '../../../generated/entity/data/glossaryTerm';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// With a reviewer, the reviewer card shows its edit control (not "Add").
const GLOSSARY = {
  ...glossaryOf('PwReadOnly', 1),
  reviewers: [
    {
      id: '0a8f0c1e-0000-4000-8000-000000000a01',
      type: 'user',
      name: 'pw_reviewer',
      fullyQualifiedName: 'pw_reviewer',
      displayName: 'PW Reviewer',
    },
  ],
};

const classification = (
  name: string,
  provider: ProviderType
): Classification => ({
  id: `00000000-0000-4000-8000-0000000000${
    provider === ProviderType.System ? 'd1' : 'd2'
  }`,
  name,
  fullyQualifiedName: name,
  displayName: name,
  description: `${name} classification`,
  provider,
  mutuallyExclusive: false,
  termCount: 0,
});
const CERTIFICATION = classification('Certification', ProviderType.System);
const USER_CLASSIFICATION = classification('PwUserTags', ProviderType.User);

const absent = (testId: string) =>
  expect(page.getByTestId(testId).query(), testId).toBeNull();

describe('Glossary for a data consumer', suiteTimeout(150_000), () => {
  const mountGlossary = async (persona: Persona) => {
    servePersona(persona);
    serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: 'PwTerm' }] }]);
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`, persona.user);

    await expect
      .element(page.getByTestId('glossary-details'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('glossary-terms-table'))
      .toHaveTextContent('PwTerm');

    await networkIdle();
  };

  // Each control is asserted present for an admin, so its absence for a data
  // consumer cannot pass on a mistyped test id.
  const GLOSSARY_CONTROLS = [
    'add-glossary',
    'add-new-tag-button-header',
    'manage-button',
    'add-domain',
    'edit-reviewer-button',
  ];
  const actionsColumn = () => page.getByText('Actions', { exact: true });

  test('an admin gets the create and manage controls', async () => {
    await mountGlossary(ADMIN);

    for (const control of GLOSSARY_CONTROLS) {
      await expect
        .element(page.getByTestId(control), { timeout: scaled(10_000) })
        .toBeVisible();
    }

    await expect.element(actionsColumn()).toBeVisible();
  });

  test('a data consumer can only view it', async () => {
    await mountGlossary(DATA_CONSUMER);

    for (const control of GLOSSARY_CONTROLS) {
      absent(control);
    }

    expect(actionsColumn().query()).toBeNull();
  });
});

describe('Tags for a data consumer', suiteTimeout(150_000), () => {
  const mountClassification = async (
    persona: Persona,
    shown: Classification
  ) => {
    servePersona(persona);
    worker.use(
      http.get('/api/v1/classifications', () =>
        HttpResponse.json({
          data: [CERTIFICATION, USER_CLASSIFICATION],
          paging: { total: 2 },
        })
      ),
      http.get('/api/v1/classifications/name/:name', ({ params }) =>
        HttpResponse.json(
          [CERTIFICATION, USER_CLASSIFICATION].find(
            (c) => c.name === params.name
          )
        )
      ),
      http.get('/api/v1/tags', () => HttpResponse.json(EMPTY_LIST))
    );
    await renderApp(`/tags/${shown.name}`, persona.user);

    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent(shown.displayName ?? '');

    await networkIdle();
  };

  test('an admin can add classifications and tags', async () => {
    await mountClassification(ADMIN, USER_CLASSIFICATION);

    await expect.element(page.getByTestId('add-classification')).toBeVisible();
    await expect.element(page.getByTestId('add-new-tag-button')).toBeVisible();
  });

  test('a data consumer cannot add a classification, or change a system one', async () => {
    await mountClassification(DATA_CONSUMER, CERTIFICATION);

    await expect.element(page.getByTestId('tags-left-panel')).toBeVisible();

    absent('add-classification');
    absent('add-new-tag-button');
    absent('manage-button');
  });

  test("a data consumer can only export a user classification's tags", async () => {
    await mountClassification(DATA_CONSUMER, USER_CLASSIFICATION);

    absent('add-new-tag-button');

    await userEvent.click(page.getByTestId('manage-button'));

    await expect.element(page.getByTestId('export-button')).toBeVisible();

    absent('import-button');
  });
});
