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
 * The status of an article and who may publish it. The whole signed-in app is real; only the
 * network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  openArticle,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DATA_STEWARD,
  Persona,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const ARTICLE = makeArticle(1, {
  displayName: 'Refund rules',
  description: '<p>Refunds take five days.</p>',
  entityStatus: EntityStatus.Unprocessed,
  version: 0.3,
});
/** Edits the text but creates no articles. */
const WRITER: Persona = {
  user: DATA_STEWARD.user,
  allowed: [Operation.ViewAll, Operation.EditDescription],
};

const status = () => page.getByTestId('article-status');
const picker = () => status().getByRole('combobox', { name: 'Status' });

const serveWorkflows = (stageWorkflows: string[]) => () =>
  worker.use(
    http.get('/api/v1/metadata/types/lifecycleStages', () =>
      HttpResponse.json({
        stages: [],
        entityTypes: [
          { entityType: 'page', stages: [], transitions: [], stageWorkflows },
        ],
      })
    )
  );

describe('The status of an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('people set it where no workflow does', async () => {
    const { pages } = await openArticle(ADMIN, ARTICLE, [], serveWorkflows([]));

    await expect.element(picker()).toHaveValue(EntityStatus.Approved);

    await userEvent.selectOptions(picker(), EntityStatus.Deprecated);

    await expect
      .poll(() => pages.current(ARTICLE.id)?.entityStatus)
      .toBe(EntityStatus.Deprecated);
    await expect.element(picker()).toHaveValue(EntityStatus.Deprecated);

    await networkIdle();
  });

  test('it is only shown where a workflow sets it', async () => {
    await openArticle(
      ADMIN,
      { ...ARTICLE, entityStatus: EntityStatus.InReview },
      [],
      serveWorkflows(['ArticleApproval'])
    );

    await expect.element(status()).toHaveTextContent('In Review');
    await expect.element(picker()).not.toBeInTheDocument();
  });

  test('text that is not published yet cannot be approved', async () => {
    await openArticle(ADMIN, ARTICLE, [], serveWorkflows([]));
    await typeInArticle(' Always.');

    await expect.element(picker()).toHaveValue(EntityStatus.Draft);
    await expect
      .element(picker().getByRole('option', { name: 'Approved' }))
      .toBeDisabled();

    await networkIdle();
  });

  test('someone who may not create articles drafts but is not offered Publish', async () => {
    await openArticle(WRITER, ARTICLE, [], serveWorkflows([]));
    await typeInArticle(' Always.');

    await expect
      .element(status())
      .toHaveTextContent('Agents read v0.3 until it is published');
    await expect
      .element(page.getByTestId('publish-article'))
      .not.toBeInTheDocument();
    await expect.element(picker()).not.toBeInTheDocument();

    await networkIdle();
  });
});
