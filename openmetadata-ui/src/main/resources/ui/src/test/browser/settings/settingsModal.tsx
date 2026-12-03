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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { useCallback } from 'react';
import { afterEach, expect } from 'vitest';
import { page } from 'vitest/browser';
import PersonalSpaceModal from '../../../components/discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal';
import { User } from '../../../generated/entity/teams/user';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { useSettingsHashSync } from '../../../hooks/useSettingsHash';
import { queryClient } from '../../../queryClient';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

/**
 * The settings modal as the AI shell mounts it (AppShell): the hash opens the
 * personal-space modal on Profile, and closing it clears the hash.
 */
const SettingsModalHost = () => {
  const isOpen = usePersonalSpaceStore((state) => state.activePanel !== null);
  const open = usePersonalSpaceStore((state) => state.open);
  const close = usePersonalSpaceStore((state) => state.close);
  const suppressHashClear = usePersonalSpaceStore(
    (state) => state.suppressHashClear
  );
  const clearSuppressHashClear = usePersonalSpaceStore(
    (state) => state.clearSuppressHashClear
  );
  const openProfile = useCallback(() => open('profile'), [open]);
  useSettingsHashSync(
    openProfile,
    isOpen,
    suppressHashClear,
    clearSuppressHashClear,
    close
  );

  return <PersonalSpaceModal />;
};

/** Opens the settings modal at `#<hash>`, e.g. `platform-settings/lineage`. */
export const renderSettings = async (hash: string, user: User = ADMIN_USER) => {
  // The Profile page reads the signed-in user it is about.
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(user)),
    http.get('/api/v1/users/name/:name', ({ params }) =>
      params.name === user.name
        ? HttpResponse.json(user)
        : HttpResponse.json(
            {
              code: 404,
              message: `user instance for ${params.name} not found`,
            },
            { status: 404 }
          )
    )
  );
  await renderApp(`/my-data#${hash}`, user, {
    router: <SettingsModalHost />,
    // The app's toast host (AppContainer) is outside the router renderApp mounts.
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('ai-profile-page'), { timeout: scaled(60_000) })
    .toBeVisible();
};

/** Registers the per-file cleanup every settings-modal test needs. */
export const resetSettingsModalAfterEach = () =>
  afterEach(() => {
    // The toast queue, the modal store and the app's query client (cached
    // permissions) are module state that outlives the unmount.
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
    usePersonalSpaceStore.setState({
      activePanel: null,
      exitGuard: null,
      suppressHashClear: false,
    });
    queryClient.clear();
  });

export type PatchOp = { op: string; path: string; value?: unknown };

export interface SettingState<T> {
  value: T;
  puts: { config_type: string; config_value: T }[];
  patches: PatchOp[][];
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
      const ops = (await request.json()) as PatchOp[];
      state.patches.push(ops);
      state.value = ops.reduce<T>((value, { op, path, value: opValue }) => {
        const key = path.replace(/^\//, '');
        const next: Record<string, unknown> = { ...value };
        if (op === 'remove') {
          delete next[key];
        } else {
          next[key] = opValue;
        }

        return next as T;
      }, state.value);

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
