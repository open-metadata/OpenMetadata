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
 * A persona's App Layout page: app mode, default landing page and per-page
 * default views, saved to the persona's document, reset, and the landing page
 * list closing on an outside click. Where a persona's users land is the
 * PersonaAppLayout Playwright spec's job (it needs a real sign-in).
 */
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { Persona } from '../../../generated/entity/teams/persona';
import {
  AppMode,
  PageViewMode,
} from '../../../generated/type/personaPreferences';
import { serveEntity } from '../fixtures/entityPage';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { DocStore, PERSONA, serveDocStore } from './customizePage';

closeToastsAfterEach();

const LAYOUT_URL = `/customize-page/${PERSONA.fullyQualifiedName}/app-layout`;

const layoutDocument = (preferences: Record<string, unknown>) => ({
  pages: [],
  navigation: null,
  personaPreferences: [
    { personaId: PERSONA.id, personaName: PERSONA.name, ...preferences },
  ],
});

const landingPage = () => page.getByTestId('default-landing-page-select');
const saveButton = () => page.getByTestId('save-button');
const radio = (mode: string) =>
  page.getByTestId(`app-mode-option-${mode}`).getByRole('radio');

const openAppLayout = async ({ fromPersonaPage = false } = {}) => {
  if (fromPersonaPage) {
    serveEntity<Persona>('personas', PERSONA);
    await renderWithToasts(`/settings/persona/${PERSONA.name}`);

    await expect
      .element(page.getByTestId('app-layout'), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(page.getByTestId('app-layout'));

    await expect.poll(currentUrl).toMatch(/\/app-layout$/);
  } else {
    await renderWithToasts(LAYOUT_URL);
  }

  await expect
    .element(page.getByTestId('app-mode-radio-group'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const preferencesOf = (store: DocStore) =>
  store.current()?.data.personaPreferences?.[0];

describe('Persona App Layout page', suiteTimeout(300_000), () => {
  test('an admin saves App Layout settings and they persist', async () => {
    const store = serveDocStore(PERSONA, layoutDocument({}));
    await openAppLayout({ fromPersonaPage: true });

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.click(page.getByTestId('app-mode-option-classic'));
    await userEvent.click(landingPage().getByRole('button'));
    await userEvent.click(page.getByRole('option', { name: /Glossary/ }));

    await expect.element(landingPage()).toHaveTextContent('/glossary');

    await userEvent.click(page.getByTestId('add-view-mode-page'));
    await userEvent.click(page.getByTestId('add-view-mode-page-domains'));
    await userEvent.click(page.getByTestId('view-mode-domains-tree'));

    await expect
      .element(page.getByTestId('view-mode-domains-tree'))
      .toHaveAttribute('aria-selected', 'true');
    await expect.element(saveButton()).toBeEnabled();

    await userEvent.click(saveButton());

    await expect.poll(() => store.patches.length).toBe(1);
    await expect.element(saveButton()).toBeDisabled();

    expect(preferencesOf(store)).toMatchObject({
      appMode: AppMode.Classic,
      defaultLandingPage: '/glossary',
      defaultViewModes: { domains: PageViewMode.Tree },
    });

    await cleanup();
    await openAppLayout();

    await expect.element(radio('classic')).toBeChecked();
    await expect.element(landingPage()).toHaveTextContent('/glossary');
    await expect
      .element(page.getByTestId('view-mode-domains-tree'))
      .toHaveAttribute('aria-selected', 'true');
  });

  test('Reset returns every setting to its default', async () => {
    serveDocStore(
      PERSONA,
      layoutDocument({
        appMode: AppMode.AI,
        defaultLandingPage: '/glossary',
        defaultViewModes: { domains: PageViewMode.Tree },
      })
    );
    await openAppLayout();

    await expect.element(radio('AI')).toBeChecked();
    await expect
      .element(page.getByTestId('view-mode-row-domains'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('reset-button'));
    await userEvent.click(page.getByTestId('unsaved-changes-modal-save'));

    await expect.element(radio('null')).toBeChecked();
    await expect.element(landingPage()).toHaveTextContent('/my-data');
    await expect
      .element(page.getByTestId('view-mode-row-domains'))
      .not.toBeInTheDocument();
    await expect.element(saveButton()).toBeEnabled();
  });

  test('clicking elsewhere on the page closes the landing page list', async () => {
    serveDocStore(PERSONA, layoutDocument({ defaultLandingPage: '/glossary' }));
    await openAppLayout();
    await userEvent.click(landingPage().getByRole('button'));

    await expect.element(page.getByRole('listbox')).toBeVisible();

    await userEvent.click(page.getByTestId('customize-page-title'));

    await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
    await expect.element(landingPage()).toHaveTextContent('/glossary');
  });
});
