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
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { afterEach, expect } from 'vitest';
import { page } from 'vitest/browser';
import PersonalSpaceModal from '../../../components/discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal';
import { User } from '../../../generated/entity/teams/user';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { useSettingsModalHost } from '../../../hooks/useSettingsModalHost';
import { queryClient } from '../../../queryClient';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { RenderAppOptions } from '../renderWithApp';
import { closeToasts, renderWithToasts } from '../session';
import { scaled } from '../timeouts';

/** The settings modal as the AI shell (AppShell) hosts it. */
const SettingsModalHost = () => {
  useSettingsModalHost();

  return <PersonalSpaceModal />;
};

export interface RenderSettingsOptions {
  /** Other users `GET /users/name/:name` answers with, besides the signed-in one. */
  users?: User[];
  wrap?: RenderAppOptions['wrap'];
  /** The test id that shows the modal has opened. */
  ready?: string;
}

/** Opens the settings modal at `#<hash>`, e.g. `platform-settings/lineage`. */
export const renderSettings = async (
  hash: string,
  user: User = ADMIN_USER,
  { users = [], wrap, ready = 'ai-profile-page' }: RenderSettingsOptions = {}
) => {
  const known = [user, ...users];
  // The Profile page reads the signed-in user it is about.
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(user)),
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const found = known.find(({ name }) => name === params.name);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json(
            {
              code: 404,
              message: `user instance for ${params.name} not found`,
            },
            { status: 404 }
          );
    })
  );
  await renderWithToasts(`/my-data#${hash}`, user, {
    router: <SettingsModalHost />,
    wrap,
  });

  await expect
    .element(page.getByTestId(ready), { timeout: scaled(60_000) })
    .toBeVisible();
};

/** Registers the per-file cleanup every settings-modal test needs. */
export const resetSettingsModalAfterEach = () =>
  afterEach(async () => {
    // File hooks run before setup.ts's, which waits for the network; clearing
    // the query client first cancels in-flight queries into unhandled rejections.
    await networkIdle();
    // The toast queue, the modal store and the app's query client (cached
    // permissions) are module state that outlives the unmount.
    closeToasts();
    usePersonalSpaceStore.setState({
      activePanel: null,
      exitGuard: null,
      suppressHashClear: false,
    });
    queryClient.clear();
  });

export interface SettingState<T> {
  value: T;
  puts: { config_type: string; config_value: T }[];
  patches: Operation[][];
}

/**
 * One system setting as the server keeps it: GET serves the stored value,
 * the generic PUT (`/system/settings`) replaces it, and a JSON Patch on the
 * typed endpoint (how `appConfiguration` keys are saved) applies to it.
 */
export const serveSetting = <T extends Record<string, unknown>>(
  configType: string,
  initial: T,
  { getUrl, wrapGet = true }: { getUrl?: string; wrapGet?: boolean } = {}
): SettingState<T> => {
  const state: SettingState<T> = { value: initial, puts: [], patches: [] };

  worker.use(
    http.get(getUrl ?? `/api/v1/system/settings/${configType}`, () =>
      HttpResponse.json(
        wrapGet
          ? { config_type: configType, config_value: state.value }
          : state.value
      )
    ),
    http.patch(`/api/v1/system/settings/${configType}`, async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      state.patches.push(ops);
      state.value = applyPatch(structuredClone(state.value), ops).newDocument;

      return HttpResponse.json({
        config_type: configType,
        config_value: state.value,
      });
    }),
    http.put('/api/v1/system/settings', async ({ request }) => {
      const body = (await request.json()) as SettingState<T>['puts'][number];
      if (body.config_type !== configType) {
        return undefined;
      }
      state.puts.push(body);
      state.value = body.config_value;

      return HttpResponse.json(body);
    })
  );

  return state;
};
