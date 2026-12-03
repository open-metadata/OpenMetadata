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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { CreateDocument } from '../../../generated/api/docStore/createDocument';
import { Document } from '../../../generated/entity/docStore/document';
import { Persona } from '../../../generated/entity/teams/persona';
import { User } from '../../../generated/entity/teams/user';
import { Page, PageType } from '../../../generated/system/ui/page';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { queryClient } from '../../../queryClient';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled } from '../timeouts';

const persona = (i: number, name: string, displayName: string): Persona => ({
  id: uid('9e450a00', i),
  name,
  fullyQualifiedName: name,
  displayName,
  description: '',
  users: [],
});

export const PERSONA = persona(1, 'pw_persona', 'PW Persona');
/** A second persona the user holds but does not default to. */
export const NAVIGATION_PERSONA = persona(
  2,
  'pw_navigation_persona',
  'PW Navigation Persona'
);

const ref = (p: Persona) => ({
  id: p.id,
  type: 'persona',
  name: p.name,
  fullyQualifiedName: p.fullyQualifiedName,
  displayName: p.displayName,
});

/**
 * An admin on `PERSONA` (its default) and `NAVIGATION_PERSONA`, as the spec's
 * user is.
 */
export const PERSONA_USER: User = {
  ...ADMIN_USER,
  personas: [ref(PERSONA), ref(NAVIGATION_PERSONA)],
  defaultPersona: ref(PERSONA),
};

export interface DocStore {
  /** The persona's stored document, if it has one yet. */
  current: () => Document | undefined;
  /** Each document the page created (`POST /docStore`). */
  creates: CreateDocument[];
  /** Each JSON-patch body the page sent to the stored document. */
  patches: Operation[][];
  /** How many times a page asked for the document. */
  reads: number;
}

/**
 * `p` by name, and its UI customization as DocStoreResource keeps it:
 * `persona.<fqn>` is a 404 until the page creates it; then GET returns it and
 * PATCH applies the JSON patch. Requests for another persona fall through, so
 * each persona can be served on its own. `saved` seeds a document the persona
 * already has, as one saved before the test began.
 */
export const serveDocStore = (
  p: Persona = PERSONA,
  saved?: Document['data']
): DocStore => {
  const fqn = `persona.${p.fullyQualifiedName}`;
  const id = p.id.replace(/^9e450a00/, 'd0c50000');
  let stored: Document | undefined = saved && {
    id,
    name: p.name,
    fullyQualifiedName: fqn,
    entityType: 'PAGE',
    data: saved,
    version: 0.1,
    domains: [],
  };
  const store: DocStore = {
    current: () => stored,
    creates: [],
    patches: [],
    reads: 0,
  };

  worker.use(
    http.get('/api/v1/personas/name/:fqn', ({ params }) =>
      params.fqn === p.fullyQualifiedName ? HttpResponse.json(p) : undefined
    ),
    http.get('/api/v1/docStore/name/:fqn', ({ params }) => {
      if (params.fqn !== fqn) {
        return undefined;
      }
      store.reads++;

      return stored
        ? HttpResponse.json(stored)
        : HttpResponse.json(
            { code: 404, message: `document instance for ${fqn} not found` },
            { status: 404 }
          );
    }),
    http.post('/api/v1/docStore', async ({ request }) => {
      const body = (await request.clone().json()) as CreateDocument;
      if (body.fullyQualifiedName !== fqn) {
        return undefined;
      }
      store.creates.push(body);
      stored = { ...body, id, version: 0.1, domains: [] } as Document;

      return HttpResponse.json(stored, { status: 201 });
    }),
    http.patch('/api/v1/docStore/:id', async ({ params, request }) => {
      if (params.id !== id) {
        return undefined;
      }
      const ops = (await request.json()) as Operation[];
      store.patches.push(ops);
      stored = applyPatch(deepClone(stored), ops).newDocument;

      return HttpResponse.json(stored);
    })
  );

  return store;
};

/** The page of `type` in the persona's stored document. */
export const savedPage = (store: DocStore, type: PageType): Page | undefined =>
  store.current()?.data.pages?.find((saved: Page) => saved.pageType === type);

/** Mounts the app with the real toast host, so a save's toast shows. */
export const renderWithToasts = (
  url: string,
  user?: User,
  options: RenderAppOptions = {}
) =>
  renderApp(url, user, {
    ...options,
    wrap: (app) => (
      <>
        <ToastProvider />
        {options.wrap ? options.wrap(app) : app}
      </>
    ),
  });

/** Toasts live in a module-level queue that outlives the page. */
export const closeToasts = () =>
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));

/** Opens the persona's Customize UI tab at `category` (e.g. `Data Assets`). */
export const openCustomizeUI = async (
  category?: string,
  renderOptions?: RenderAppOptions,
  p: Persona = PERSONA
) => {
  await renderWithToasts(
    `/settings/persona/${p.name}#customize-ui`,
    undefined,
    renderOptions
  );
  const picker = page.getByTestId('customize-ui-options');

  await expect
    .element(picker.getByText('Navigation', { exact: true }), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  if (category) {
    await userEvent.click(picker.getByText(category, { exact: true }));
  }

  return picker;
};

/**
 * Saves the customize page and waits for the server's answer: the toast says
 * whether the layout was created or updated.
 */
export const saveLayout = async (operation: 'created' | 'updated') => {
  await userEvent.click(page.getByTestId('save-button'));

  await expect
    .element(page.getByText(`Page layout ${operation} successfully.`))
    .toBeVisible();
};

/**
 * Leaves the customize page and signs in as a user on `PERSONA`, as the
 * spec's second browser does: the persona's pages come from its document.
 */
export const switchToPersonaUser = async () => {
  await cleanup();
  closeToasts();
  // Entity permissions are cached on the app's queryClient per user.
  queryClient.clear();
  useApplicationStore.setState({
    selectedPersona: PERSONA_USER.defaultPersona,
  });
};
