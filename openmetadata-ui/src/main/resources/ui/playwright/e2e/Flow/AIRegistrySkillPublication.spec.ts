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
import { TextReader, Uint8ArrayWriter, ZipWriter } from '@zip.js/zip.js';
import { SearchIndex } from '../../../src/enums/search.enum';
import type { AISkill } from '../../../src/generated/entity/ai/aiSkill';
import { expect, test } from '../../support/fixtures/isolatedUser';
import {
  expectNoRegistryReview,
  followRegistryReview,
  selectedRegistryReview,
  waitForRegistryReviewTask,
} from '../../utils/aiRegistryReview';
import { deleteFixtureEntity, okJson } from '../../utils/apiResponse';
import { getWorkerAdminAPIContext, uuid } from '../../utils/common';
import { waitForSearchIndexed } from '../../utils/polling';
import { switchToAiModeViaSidebarSwitcher } from '../Utils/appMode';

test.use({ storageState: 'playwright/.auth/admin.json' });

test(
  'A reviewed archive publishes the uploaded Markdown and nested file across later draft edits',
  { tag: ['@Governance'] },
  async ({ page, freshUserPage }) => {
    test.slow();
    const api = await getWorkerAdminAPIContext();
    const reviewer = freshUserPage.user.responseData;
    const name = `catalog-handoff-${uuid()}`;
    const instructions = '# Catalog handoff\r\n\r\nWrite a résumé.\r\n';
    const path = 'references/operations/handoff.md';
    const content = 'Confirm the café dataset owner.\r\n';
    const zip = new ZipWriter(new Uint8ArrayWriter(), { useWebWorkers: false });
    await zip.add('SKILL.md', new TextReader(instructions));
    await zip.add(path, new TextReader(content));
    const buffer = Buffer.from(await zip.close());
    let skillId = '';

    try {
      await test.step('Upload the two files and submit the skill', async () => {
        await waitForSearchIndexed(api, reviewer.name, SearchIndex.USER, {
          matchBy: 'nameOrDisplayName',
        });
        await page.goto('/ai-registry');
        await page
          .getByRole('button', { name: /^Register (?:an )?AI asset$/i })
          .click();
        const form = page.getByTestId('registry-asset-form');
        await form.getByRole('button', { name: /Asset type/i }).click();
        await page
          .getByRole('option', { name: 'AI Skill', exact: true })
          .click();
        await form
          .getByRole('textbox', { name: 'Name', exact: true })
          .fill(name);
        const next = form.getByRole('button', {
          name: 'Continue',
          exact: true,
        });
        await next.click();
        await form.getByText('Upload .zip / .skill', { exact: true }).click();
        await form.getByTestId('skill-package-input').setInputFiles({
          name: 'handoff.skill',
          mimeType: 'application/zip',
          buffer,
        });
        await expect(form.getByText(path, { exact: true })).toBeVisible();
        await next.click();
        const reviewers = form.getByRole('combobox', {
          name: 'Reviewers',
          exact: true,
        });
        await reviewers.fill(reviewer.name);
        await page
          .getByRole('option')
          .filter({ hasText: reviewer.name })
          .click();
        await reviewers.press('Escape');
        const created = page.waitForResponse(
          (r) =>
            new URL(r.url()).pathname === '/api/v1/aiSkills' &&
            r.request().method() === 'POST'
        );
        const submitted = page.waitForResponse(
          (r) =>
            r.url().endsWith('/submitForReview') &&
            r.request().method() === 'POST'
        );
        await form.getByRole('button', { name: 'Submit for review' }).click();
        const draft = await okJson<AISkill>(
          await created,
          'Create skill from archive'
        );
        skillId = draft.id;
        expect(draft.entityStatus).toBe('Draft');
        await okJson(await submitted, 'Submit uploaded skill');
      });

      const skillPath = `/api/v1/aiSkills/${skillId}`;
      const publishedPath = `${skillPath}/published`;
      expect((await api.get(publishedPath)).status()).toBe(404);
      await test.step('Approve the uploaded package inside the skill as its assigned reviewer', async () => {
        const taskId = await waitForRegistryReviewTask(
          api,
          skillId,
          reviewer.id
        );
        const assetPath = `/ai-registry/aiSkill/${encodeURIComponent(name)}`;
        await expectNoRegistryReview(page, assetPath);
        const reviewerPage = freshUserPage.page;
        await followRegistryReview(reviewerPage, assetPath, taskId);
        await switchToAiModeViaSidebarSwitcher(reviewerPage);
        await followRegistryReview(reviewerPage, assetPath, taskId);
        const panel = await selectedRegistryReview(reviewerPage);
        await expect(panel.getByTestId('task-about-link')).toHaveText(name);
        const resolved = reviewerPage.waitForResponse(
          (r) => new URL(r.url()).pathname === `/api/v1/tasks/${taskId}/resolve`
        );
        await panel.getByTestId('task-approve').click();
        await okJson(await resolved, 'Approve skill package');
      });

      await test.step('Read the original archive entries before and after a new draft', async () => {
        await expect
          .poll(async () => (await api.get(publishedPath)).status(), {
            timeout: 60_000,
          })
          .toBe(200);
        const assertUploadedPackage = async () => {
          const published = await okJson<AISkill>(
            await api.get(publishedPath),
            'Read published package'
          );
          expect(published.instructions).toBe(instructions);
          expect(published.files).toEqual([
            expect.objectContaining({
              path,
              content,
              sizeBytes: Buffer.byteLength(content),
            }),
          ]);
        };
        await assertUploadedPackage();
        const edit = await api.patch(skillPath, {
          headers: { 'Content-Type': 'application/json-patch+json' },
          data: [
            {
              op: 'replace',
              path: '/instructions',
              value: 'Unreviewed instructions',
            },
            {
              op: 'replace',
              path: '/files/0/content',
              value: 'Unreviewed reference',
            },
          ],
        });
        const draft = await okJson<AISkill>(edit, 'Edit both draft entries');
        expect(draft.entityStatus).toBe('Draft');
        expect(draft.instructions).toBe('Unreviewed instructions');
        expect(draft.files?.[0].content).toBe('Unreviewed reference');
        await assertUploadedPackage();
      });
    } finally {
      if (skillId) {
        await deleteFixtureEntity(
          api,
          `/api/v1/aiSkills/${skillId}?hardDelete=true`
        );
      }
    }
  }
);
