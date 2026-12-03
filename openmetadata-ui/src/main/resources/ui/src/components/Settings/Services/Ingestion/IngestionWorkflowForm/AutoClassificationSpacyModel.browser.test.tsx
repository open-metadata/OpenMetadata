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
import '../../../../../test/browser/entity-matrix/entityMatrix';
import { makeDatabaseService } from '../../../../../test/browser/fixtures/services';
import { ADMIN_USER } from '../../../../../test/browser/fixtures/user';
import { worker } from '../../../../../test/browser/msw';
import { networkIdle } from '../../../../../test/browser/network';
import { renderApp } from '../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../test/browser/timeouts';

const SERVICE_FQN = 'pw_database_service';
const PIPELINE_ID = '9a7c4b2e-0000-4000-8000-000000000001';

const spacyModelInput = () => page.getByCSS('input[id="root/spacyModel"]');
const nextButton = () => page.getByTestId('next-button');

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

      // Valid package name advances to step 2 and is included in the POST body.
      await userEvent.clear(spacyModelInput());
      await userEvent.fill(spacyModelInput(), 'en_core_web_trf');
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
  }
);
