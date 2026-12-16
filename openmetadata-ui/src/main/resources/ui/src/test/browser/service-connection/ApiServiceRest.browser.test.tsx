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
 * playwright/e2e/Flow/ApiServiceRest.spec.ts: a REST API service is added
 * through Add Service (name check, description, OpenAPI URL and token, test
 * connection), created with AutoPilot triggered for it, renamed from the
 * manage menu and hard deleted, with the toast the finished delete job sends.
 * That the server creates, patches and deletes the service is
 * APIServiceResourceIT's.
 */
import { http, HttpResponse } from 'msw';
import { Socket } from 'socket.io-client';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import NavBar from '../../../components/NavBar/NavBar';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { CreateAPIService } from '../../../generated/api/services/createApiService';
import { APIService } from '../../../generated/entity/services/apiService';
import { pushSocket } from '../fixtures/csvImport';
import { serveEntity } from '../fixtures/entityPage';
import { makeApiService } from '../fixtures/services';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  connectionDialog,
  field,
  overlaySettled,
  serveServicePage,
  serveTestConnection,
} from './serviceConnection';

const NAME = 'pw-api-service-rest';
const DISPLAY_NAME = 'API Service REST';
const DESCRIPTION = 'Testing API service';
const SCHEMA_URL = 'https://example.com/swagger.json';
const TOKEN = 'api-token';

const STEPS = [
  { name: 'CheckAccess', mandatory: true, description: 'Validate access' },
];
const PASSED = [
  { name: 'CheckAccess', passed: true, mandatory: true, message: 'Connected' },
];

/**
 * The REST service as the server keeps it: the name is free until
 * `POST /services/apiServices` creates it, and from then on it is served
 * like any entity (PATCH applies, async DELETE). Records the name checks,
 * the create body and each AutoPilot trigger.
 */
const serveApiService = () => {
  const created = { ...makeApiService(), name: NAME, fullyQualifiedName: NAME };
  const entity = serveEntity<APIService>('services/apiServices', created);
  const state = {
    entity,
    nameChecks: [] as string[],
    creates: [] as CreateAPIService[],
    autoPilot: [] as unknown[],
  };
  let exists = false;

  worker.use(
    http.get('/api/v1/services/apiServices/name/:name', ({ params }) => {
      state.nameChecks.push(String(params.name));

      // Once created, the entity handler answers.
      return exists
        ? undefined
        : HttpResponse.json(
            {
              code: 404,
              message: `apiService instance for ${params.name} not found`,
            },
            { status: 404 }
          );
    }),
    http.post('/api/v1/services/apiServices', async ({ request }) => {
      const body = (await request.json()) as CreateAPIService;
      state.creates.push(body);
      exists = true;
      entity.replace({ ...created, description: body.description });

      return HttpResponse.json(entity.current(), { status: 201 });
    }),
    http.post(
      '/api/v1/apps/trigger/AutoPilotApplication',
      async ({ request }) => {
        state.autoPilot.push(await request.json());

        return HttpResponse.json({});
      }
    )
  );

  return state;
};

/** What the NavBar (the delete channel's listener) reads. */
const serveNavBar = () =>
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.0.0' })
    ),
    http.get('/api/v1/system/search/nlq', () =>
      HttpResponse.json({ enabled: false })
    ),
    http.get('/api/v1/domains/hierarchy', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    )
  );

describe('API service (REST)', suiteTimeout(180_000), () => {
  test('is added with a tested connection, renamed and hard deleted', async () => {
    const server = serveApiService();
    const connection = serveTestConnection(STEPS, PASSED);
    serveServicePage(['apiCollections', 'services/apiServices']);
    serveNavBar();
    const socket = pushSocket();

    await renderWithToasts('/apiServices/add-service', undefined, {
      router: (
        <>
          <NavBar />
          <AuthenticatedAppRouter />
        </>
      ),
      wrap: (app) => (
        <WebSocketContext.Provider
          value={{ socket: socket as unknown as Socket }}>
          {app}
        </WebSocketContext.Provider>
      ),
    });

    await expect
      .element(page.getByTestId('Rest'), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(page.getByTestId('Rest'));
    await userEvent.fill(page.getByTestId('service-name'), NAME);

    await expect.poll(() => server.nameChecks).toContain(NAME);

    await userEvent.click(page.getByTestId('add-description-button'));
    const editor = page.getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.click(editor);
    await userEvent.keyboard(DESCRIPTION);

    await expect.poll(() => editor.element().textContent).toBe(DESCRIPTION);

    await userEvent.fill(
      field('root/openAPISchemaConnection/openAPISchemaURL'),
      SCHEMA_URL
    );
    await userEvent.fill(field('root/token'), TOKEN);
    await userEvent.click(page.getByTestId('test-connection-btn'));

    await expect.poll(() => connection.created).toHaveLength(1);

    expect(connection.created[0].request).toMatchObject({
      connection: {
        config: {
          type: 'Rest',
          openAPISchemaConnection: { openAPISchemaURL: SCHEMA_URL },
          token: TOKEN,
        },
      },
    });

    await expect.element(connectionDialog()).toBeVisible();

    await overlaySettled();
    await userEvent.click(page.getByTestId('test-connection-close'));
    await userEvent.click(page.getByTestId('next-button'));
    await userEvent.click(
      page.getByRole('button', { name: 'Create & Deploy' }),
      { timeout: scaled(30_000) }
    );

    await expect.poll(() => server.creates).toHaveLength(1);

    expect(server.creates[0]).toMatchObject({
      name: NAME,
      serviceType: 'Rest',
      description: `<p>${DESCRIPTION}</p>`,
      connection: {
        config: {
          type: 'Rest',
          openAPISchemaConnection: { openAPISchemaURL: SCHEMA_URL },
          token: TOKEN,
        },
      },
    });

    await expect
      .poll(() => server.autoPilot)
      .toEqual([{ entityLink: `<#E::apiService::${NAME}>` }]);
    await expect
      .poll(currentUrl, { timeout: scaled(30_000) })
      .toMatch(new RegExp(`^/service/apiServices/${NAME}`));
    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent(NAME);

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('rename-button'));
    await userEvent.fill(
      page.getByRole('textbox', { name: /Display Name/ }),
      DISPLAY_NAME
    );
    await userEvent.click(page.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(DISPLAY_NAME);

    expect(server.entity.patches).toEqual([
      [{ op: 'add', path: '/displayName', value: DISPLAY_NAME }],
    ]);

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button'));

    await expect.element(page.getByTestId('delete-modal')).toBeVisible();

    await userEvent.click(page.getByTestId('hard-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .poll(() => server.entity.deletes)
      .toEqual(['?hardDelete=true&recursive=true']);

    socket.emit(
      'deleteEntityChannel',
      JSON.stringify({
        jobId: 'delete-job-1',
        status: 'COMPLETED',
        entityName: NAME,
        error: null,
      })
    );

    await expect
      .element(page.getByText(`"${NAME}" deleted successfully!`))
      .toBeVisible();
  });
});
