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
import { Operation as JsonPatchOperation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { CreateIngestionPipeline } from '../../../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { IngestionPipeline } from '../../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
// Registers the `getByCSS` locator.
import { openPicker } from '../../../../../test/browser/entity-matrix/entityMatrix';
import { makeDatabaseService } from '../../../../../test/browser/fixtures/services';
import { ADMIN_USER } from '../../../../../test/browser/fixtures/user';
import { worker } from '../../../../../test/browser/msw';
import { networkIdle } from '../../../../../test/browser/network';
import { renderApp } from '../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../test/browser/timeouts';

const SERVICE_FQN = 'pw_database_service';
const PIPELINE_ID = '9a7c4b2e-0000-4000-8000-000000000001';

const spacyModelInput = () => page.getByCSS('input[id="root/spacyModel"]');
const classificationLanguageTrigger = () =>
  page.getByCSS('button[id="root/classificationLanguage"]');
const nextButton = () => page.getByTestId('next-button');
const backButton = () => page.getByTestId('previous-button');

const selectClassificationLanguage = async (language: string) => {
  const option = page.getByTestId(`select-option-${language}`);

  await expect.element(option).not.toBeInTheDocument();

  await openPicker(classificationLanguageTrigger(), option);

  await expect.element(option).toBeVisible();

  await userEvent.click(option);

  await expect.element(option).not.toBeInTheDocument();
};

describe(
  'Auto Classification spaCy model browser flow',
  suiteTimeout(150_000),
  () => {
    test('rejects invalid input, saves an override on create, and removes it on edit clear', async () => {
      const service = {
        ...makeDatabaseService(),
        owners: [
          {
            id: ADMIN_USER.id,
            type: 'user',
            name: ADMIN_USER.name,
            displayName: ADMIN_USER.displayName,
            fullyQualifiedName: ADMIN_USER.fullyQualifiedName,
          },
        ],
      };

      const creates: CreateIngestionPipeline[] = [];
      const patches: JsonPatchOperation[][] = [];
      let storedPipeline: IngestionPipeline | undefined;

      worker.use(
        http.get(`/api/v1/services/databaseServices/name/${SERVICE_FQN}`, () =>
          HttpResponse.json(service)
        ),
        http.post(
          '/api/v1/services/ingestionPipelines',
          async ({ request }) => {
            const payload = (await request.json()) as CreateIngestionPipeline;
            creates.push(payload);
            storedPipeline = {
              id: PIPELINE_ID,
              name: payload.name,
              displayName: payload.displayName,
              fullyQualifiedName: `${SERVICE_FQN}.${payload.name}`,
              pipelineType: payload.pipelineType,
              service: {
                id: service.id,
                type: 'databaseService',
                name: service.name,
                fullyQualifiedName: service.fullyQualifiedName,
              },
              sourceConfig: payload.sourceConfig,
              airflowConfig: payload.airflowConfig,
              loggerLevel: payload.loggerLevel,
              raiseOnError: payload.raiseOnError,
              owners: payload.owners,
              deployed: true,
              enabled: true,
            };

            return HttpResponse.json(storedPipeline, { status: 201 });
          }
        ),
        http.post(
          `/api/v1/services/ingestionPipelines/deploy/${PIPELINE_ID}`,
          () =>
            HttpResponse.json({
              code: 200,
              platform: 'airflow',
              version: '2.10',
            })
        ),
        http.get('/api/v1/services/ingestionPipelines/name/:fqn', () => {
          if (!storedPipeline) {
            return HttpResponse.json({ code: 404 }, { status: 404 });
          }

          return HttpResponse.json(storedPipeline);
        }),
        http.patch(
          `/api/v1/services/ingestionPipelines/${PIPELINE_ID}`,
          async ({ request }) => {
            const ops = (await request.json()) as JsonPatchOperation[];
            patches.push(ops);

            if (storedPipeline) {
              const nextConfig = {
                ...(storedPipeline.sourceConfig.config as Record<
                  string,
                  unknown
                >),
              };
              for (const op of ops) {
                if (
                  op.op === 'remove' &&
                  op.path === '/sourceConfig/config/spacyModel'
                ) {
                  delete nextConfig.spacyModel;
                } else if (
                  op.op === 'replace' &&
                  op.path === '/sourceConfig/config/classificationLanguage'
                ) {
                  nextConfig.classificationLanguage = op.value;
                }
              }
              storedPipeline = {
                ...storedPipeline,
                sourceConfig: { config: nextConfig },
              };
            }

            return HttpResponse.json(storedPipeline ?? {});
          }
        )
      );

      await renderApp(
        `/service/databaseServices/${SERVICE_FQN}/add-ingestion/autoClassification`
      );

      await expect
        .element(spacyModelInput(), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(nextButton()).toBeEnabled();

      // Invalid value is blocked client-side before moving to step 2.
      await userEvent.fill(spacyModelInput(), '../etc/passwd');
      await userEvent.click(nextButton());

      await expect
        .element(page.getByText(/spaCy Model is invalid/i))
        .toBeVisible();

      await networkIdle();

      expect(creates).toEqual([]);

      // A pasted package name with spaces advances and is trimmed in the POST.
      await userEvent.clear(spacyModelInput());
      await userEvent.fill(spacyModelInput(), '  en_core_web_trf  ');
      await userEvent.click(nextButton());

      // Step 2: submit create & deploy.
      await expect.element(nextButton()).toHaveTextContent(/Add & Deploy/i);

      await userEvent.click(nextButton());

      await expect.poll(() => creates.length).toBe(1);

      expect(creates[0].pipelineType).toBe('autoClassification');
      expect(creates[0].sourceConfig.config).toEqual(
        expect.objectContaining({
          type: 'AutoClassification',
          spacyModel: 'en_core_web_trf',
        })
      );

      await networkIdle();

      // Reopen the saved pipeline on the Edit page, confirm readback, then clear.
      const savedFqn = storedPipeline?.fullyQualifiedName;

      expect(savedFqn).toBeTruthy();

      await cleanup();
      await renderApp(
        `/service/databaseServices/${SERVICE_FQN}/edit-ingestion/${encodeURIComponent(
          savedFqn as string
        )}/autoClassification`
      );

      await expect
        .element(spacyModelInput(), { timeout: scaled(60_000) })
        .toHaveValue('en_core_web_trf');
      await expect.element(nextButton()).toBeEnabled();

      await userEvent.clear(spacyModelInput());
      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Submit/i);

      await userEvent.click(nextButton());

      await expect.poll(() => patches.length).toBe(1);

      expect(patches[0]).toContainEqual({
        op: 'remove',
        path: '/sourceConfig/config/spacyModel',
      });
      expect(
        patches[0].filter(
          (op) =>
            op.path === '/sourceConfig/config/spacyModel' && op.op !== 'remove'
        )
      ).toEqual([]);

      await networkIdle();
    });

    test('disables spacyModel for Any language, warns before clearing an override on Edit, and patches cleanly', async () => {
      const service = {
        ...makeDatabaseService(),
        owners: [
          {
            id: ADMIN_USER.id,
            type: 'user',
            name: ADMIN_USER.name,
            displayName: ADMIN_USER.displayName,
            fullyQualifiedName: ADMIN_USER.fullyQualifiedName,
          },
        ],
      };

      const creates: CreateIngestionPipeline[] = [];
      const patches: JsonPatchOperation[][] = [];
      let storedPipeline: IngestionPipeline | undefined;

      worker.use(
        http.get(`/api/v1/services/databaseServices/name/${SERVICE_FQN}`, () =>
          HttpResponse.json(service)
        ),
        http.post(
          '/api/v1/services/ingestionPipelines',
          async ({ request }) => {
            const payload = (await request.json()) as CreateIngestionPipeline;
            creates.push(payload);
            storedPipeline = {
              id: PIPELINE_ID,
              name: payload.name,
              displayName: payload.displayName,
              fullyQualifiedName: `${SERVICE_FQN}.${payload.name}`,
              pipelineType: payload.pipelineType,
              service: {
                id: service.id,
                type: 'databaseService',
                name: service.name,
                fullyQualifiedName: service.fullyQualifiedName,
              },
              sourceConfig: payload.sourceConfig,
              airflowConfig: payload.airflowConfig,
              loggerLevel: payload.loggerLevel,
              raiseOnError: payload.raiseOnError,
              owners: payload.owners,
              deployed: true,
              enabled: true,
            };

            return HttpResponse.json(storedPipeline, { status: 201 });
          }
        ),
        http.post(
          `/api/v1/services/ingestionPipelines/deploy/${PIPELINE_ID}`,
          () =>
            HttpResponse.json({
              code: 200,
              platform: 'airflow',
              version: '2.10',
            })
        ),
        http.get('/api/v1/services/ingestionPipelines/name/:fqn', () => {
          if (!storedPipeline) {
            return HttpResponse.json({ code: 404 }, { status: 404 });
          }

          return HttpResponse.json(storedPipeline);
        }),
        http.patch(
          `/api/v1/services/ingestionPipelines/${PIPELINE_ID}`,
          async ({ request }) => {
            const ops = (await request.json()) as JsonPatchOperation[];
            patches.push(ops);

            if (storedPipeline) {
              const nextConfig = {
                ...(storedPipeline.sourceConfig.config as Record<
                  string,
                  unknown
                >),
              };
              for (const op of ops) {
                if (
                  op.op === 'remove' &&
                  op.path === '/sourceConfig/config/spacyModel'
                ) {
                  delete nextConfig.spacyModel;
                } else if (
                  op.op === 'replace' &&
                  op.path === '/sourceConfig/config/classificationLanguage'
                ) {
                  nextConfig.classificationLanguage = op.value;
                }
              }
              storedPipeline = {
                ...storedPipeline,
                sourceConfig: { config: nextConfig },
              };
            }

            return HttpResponse.json(storedPipeline ?? {});
          }
        )
      );

      await renderApp(
        `/service/databaseServices/${SERVICE_FQN}/add-ingestion/autoClassification`
      );

      await expect
        .element(spacyModelInput(), { timeout: scaled(60_000) })
        .toBeEnabled();

      // Selecting Any keeps spacyModel visible, disables it, and explains why.
      await selectClassificationLanguage('any');

      await expect.element(spacyModelInput()).toBeVisible();
      await expect.element(spacyModelInput()).toBeDisabled();
      await expect
        .element(
          page.getByText(
            /Select a specific classification language to choose a spaCy model\. With Any, each language uses its default model\./
          )
        )
        .toBeVisible();
      expect(
        page
          .getByText(/Saving will clear the configured spaCy model override\./)
          .query()
      ).toBeNull();

      // Choosing a specific language re-enables the override field for saving.
      await selectClassificationLanguage('fr');

      await expect.element(spacyModelInput()).toBeEnabled();
      await expect
        .element(spacyModelInput())
        .not.toHaveAttribute('placeholder', 'en_core_web_trf');

      await userEvent.fill(spacyModelInput(), 'en_core_web_trf');

      // Moving to step 2 under Any and returning via Back keeps the typed draft intact.
      await selectClassificationLanguage('any');
      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Add & Deploy/i);
      expect(creates).toEqual([]);

      await userEvent.click(backButton());

      await expect.element(spacyModelInput()).toBeDisabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');
      await expect
        .element(
          page.getByText(
            /Saving will clear the configured spaCy model override\./
          )
        )
        .toBeVisible();

      await selectClassificationLanguage('fr');

      await expect.element(spacyModelInput()).toBeEnabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');

      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Add & Deploy/i);

      await userEvent.click(nextButton());

      await expect.poll(() => creates.length).toBe(1);
      expect(creates[0].sourceConfig.config).toEqual(
        expect.objectContaining({
          type: 'AutoClassification',
          classificationLanguage: 'fr',
          spacyModel: 'en_core_web_trf',
        })
      );

      await networkIdle();

      // Reopen on Edit: switching to Any warns that saving will clear the override.
      const savedFqn = storedPipeline?.fullyQualifiedName;

      expect(savedFqn).toBeTruthy();

      await cleanup();
      await renderApp(
        `/service/databaseServices/${SERVICE_FQN}/edit-ingestion/${encodeURIComponent(
          savedFqn as string
        )}/autoClassification`
      );

      await expect
        .element(spacyModelInput(), { timeout: scaled(60_000) })
        .toHaveValue('en_core_web_trf');
      await expect.element(spacyModelInput()).toBeEnabled();

      await selectClassificationLanguage('any');

      await expect.element(spacyModelInput()).toBeDisabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');
      await expect
        .element(
          page.getByText(
            /Saving will clear the configured spaCy model override\./
          )
        )
        .toBeVisible();

      // Switching back before saving retains the override and hides the warning.
      await selectClassificationLanguage('fr');

      await expect.element(spacyModelInput()).toBeEnabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');
      expect(
        page
          .getByText(/Saving will clear the configured spaCy model override\./)
          .query()
      ).toBeNull();

      // Switch to Any, move to Schedule (Next), return via Back, switch back to French,
      // and Submit: the draft override survives Next/Back and is NOT removed on PATCH.
      await selectClassificationLanguage('any');
      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Submit/i);
      expect(patches).toEqual([]);

      await userEvent.click(backButton());

      await expect.element(spacyModelInput()).toBeDisabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');
      await expect
        .element(
          page.getByText(
            /Saving will clear the configured spaCy model override\./
          )
        )
        .toBeVisible();

      await selectClassificationLanguage('fr');

      await expect.element(spacyModelInput()).toBeEnabled();
      await expect.element(spacyModelInput()).toHaveValue('en_core_web_trf');

      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Submit/i);

      await userEvent.click(nextButton());

      await expect.poll(() => patches.length).toBe(1);
      expect(
        patches[0].filter((op) =>
          op.path.startsWith('/sourceConfig/config/spacyModel')
        )
      ).toEqual([]);
      expect(
        patches[0].filter((op) =>
          op.path.startsWith('/sourceConfig/config/classificationLanguage')
        )
      ).toEqual([]);
      expect(storedPipeline?.sourceConfig.config).toEqual(
        expect.objectContaining({
          classificationLanguage: 'fr',
          spacyModel: 'en_core_web_trf',
        })
      );

      await networkIdle();

      // Reopen Edit, switch to Any, stay on Any across Next -> Submit:
      // PATCH replaces classificationLanguage and removes spacyModel on actual save.
      await cleanup();
      await renderApp(
        `/service/databaseServices/${SERVICE_FQN}/edit-ingestion/${encodeURIComponent(
          savedFqn as string
        )}/autoClassification`
      );

      await expect
        .element(spacyModelInput(), { timeout: scaled(60_000) })
        .toHaveValue('en_core_web_trf');

      await selectClassificationLanguage('any');
      await userEvent.click(nextButton());

      await expect.element(nextButton()).toHaveTextContent(/Submit/i);

      await userEvent.click(nextButton());

      await expect.poll(() => patches.length).toBe(2);
      expect(patches[1]).toContainEqual({
        op: 'replace',
        path: '/sourceConfig/config/classificationLanguage',
        value: 'any',
      });
      expect(patches[1]).toContainEqual({
        op: 'remove',
        path: '/sourceConfig/config/spacyModel',
      });

      await networkIdle();
    });
  }
);
