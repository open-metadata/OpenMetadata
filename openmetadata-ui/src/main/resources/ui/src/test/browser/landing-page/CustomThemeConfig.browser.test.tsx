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
 * playwright/e2e/Pages/CustomThemeConfig.spec.ts: the Appearance settings
 * page validates logo URLs, saves the custom theme and applies it, and resets
 * it. The saved setting is `PUT /system/settings`; the server keeping it is
 * `SystemResourceIT#test_updateCustomUIThemePreference`.
 */
import { http, HttpResponse } from 'msw';
import { ReactNode } from 'react';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ThemeProvider as UntitledUIThemeProvider } from '../../../context/UntitledUIThemeProvider/theme-provider';
import { Settings } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const LOGO = 'https://custom-logo.png';
const MONOGRAM = 'https://custom-monogram.png';

const THEME = {
  primaryColor: '#6809dc',
  infoColor: '#2196f3',
  successColor: '#008376',
  hoverColor: '#d1e9ff',
  selectedColor: '#175cd3',
  warningColor: '#ffc34e',
  errorColor: '#ff4c3b',
};

/** The brand colours, applied the way `AuthenticatedApp` applies them. */
const BrandedTheme = ({ children }: { children: ReactNode }) => {
  const customTheme = useApplicationStore(
    (state) => state.applicationConfig?.customTheme
  );

  return (
    <UntitledUIThemeProvider brandColors={customTheme}>
      {children}
    </UntitledUIThemeProvider>
  );
};

/** A 1×1 transparent PNG. */
const PIXEL = Uint8Array.from(
  atob(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII='
  ),
  (c) => c.charCodeAt(0)
);

interface ThemeServer {
  saves: Settings[];
  /** How many times the page fetched each image URL. */
  images: Record<string, number>;
}

/**
 * `PUT /system/settings` as the server answers it, and the logo and monogram
 * images, answered locally and counted (the service worker sees the page's
 * image requests too), so no test reaches the network.
 */
const serveAppearance = (): ThemeServer => {
  const server: ThemeServer = { saves: [], images: {} };
  worker.use(
    http.put('/api/v1/system/settings', async ({ request }) => {
      const body = (await request.json()) as Settings;
      server.saves.push(body);

      return HttpResponse.json(body);
    }),
    ...[LOGO, MONOGRAM].map((url) =>
      http.get(`${url}/`, () => {
        server.images[url] = (server.images[url] ?? 0) + 1;

        // Not cached, so every fetch the page makes reaches the count.
        return new HttpResponse(PIXEL, {
          headers: { 'Cache-Control': 'no-store', 'Content-Type': 'image/png' },
        });
      })
    )
  );

  return server;
};

const openAppearance = async () => {
  await renderApp('/settings/preferences/appearance', undefined, {
    wrap: (app) => <BrandedTheme>{app}</BrandedTheme>,
  });

  await expect
    .element(page.getByTestId('customLogoUrlPath'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

/** Saves and waits for the server's answer. */
const clickAndAwaitSave = async (testId: string, server: ThemeServer) => {
  const before = server.saves.length;
  await userEvent.click(page.getByTestId(testId));

  await expect.poll(() => server.saves.length).toBe(before + 1);

  await networkIdle();
  // The pointer still rests on the button; read its resting colour.
  await userEvent.unhover(page.getByTestId(testId));

  return server.saves[before];
};

const backgroundOf = (testId: string) =>
  getComputedStyle(page.getByTestId(testId).element()).backgroundColor;

const cssVar = (name: string) =>
  getComputedStyle(document.documentElement).getPropertyValue(name).trim();

describe('Custom theme config page', suiteTimeout(120_000), () => {
  afterEach(() => {
    // The brand colours are CSS variables on <html>, which outlives the page.
    document.documentElement.removeAttribute('style');
  });

  test('update and reset the custom theme config', async () => {
    const server = serveAppearance();
    await openAppearance();

    await userEvent.fill(
      page.getByTestId('customLogoUrlPath'),
      'incorrect url'
    );

    await expect
      .element(page.getByText('Logo URL is not valid url'))
      .toBeVisible();

    await userEvent.fill(page.getByTestId('customLogoUrlPath'), LOGO);

    await userEvent.fill(
      page.getByTestId('customMonogramUrlPath'),
      'incorrect url'
    );

    await expect
      .element(page.getByText('Monogram URL is not valid url'))
      .toBeVisible();

    await userEvent.fill(page.getByTestId('customMonogramUrlPath'), MONOGRAM);

    for (const [name, color] of Object.entries(THEME)) {
      await userEvent.fill(page.getByTestId(`${name}-color-input`), color);
    }

    const saved = await clickAndAwaitSave('save-btn', server);

    expect(saved.config_value).toMatchObject({
      customLogoConfig: {
        customLogoUrlPath: LOGO,
        customMonogramUrlPath: MONOGRAM,
      },
      customTheme: THEME,
    });
    await expect.poll(() => backgroundOf('save-btn')).toBe('rgb(104, 9, 220)');

    const reset = await clickAndAwaitSave('reset-button', server);

    expect(reset.config_value).toMatchObject({
      customTheme: { primaryColor: '', hoverColor: '' },
    });
    await expect
      .poll(() => backgroundOf('reset-button'))
      .toBe('rgb(21, 112, 239)');
  });

  test('update the hover and selected colours', async () => {
    const server = serveAppearance();
    await openAppearance();

    await userEvent.fill(page.getByTestId('hoverColor-color-input'), '#d1ffeb');
    await userEvent.fill(
      page.getByTestId('selectedColor-color-input'),
      '#1d6713'
    );
    await clickAndAwaitSave('save-btn', server);

    await expect
      .poll(() => ({
        hoverColor: cssVar('--tw-color-brand-100'),
        selectedColor: cssVar('--tw-color-brand-700'),
      }))
      .toEqual({ hoverColor: '#d1ffeb', selectedColor: '#1d6713' });

    await clickAndAwaitSave('reset-button', server);

    await expect
      .poll(() => backgroundOf('reset-button'))
      .toBe('rgb(21, 112, 239)');
  });

  test('saving fetches the monogram at most once', async () => {
    const server = serveAppearance();
    await openAppearance();

    await userEvent.fill(page.getByTestId('customMonogramUrlPath'), MONOGRAM);
    await userEvent.fill(page.getByTestId('customLogoUrlPath'), LOGO);

    // The previews load the images as they are typed; count from the save.
    await expect.poll(() => server.images[MONOGRAM] ?? 0).toBeGreaterThan(0);

    server.images[MONOGRAM] = 0;

    await clickAndAwaitSave('save-btn', server);

    // Every preview and brand image on the page has finished loading.
    await expect
      .poll(() => Array.from(document.images).every((image) => image.complete))
      .toBe(true);

    expect(server.images[MONOGRAM] ?? 0).toBeLessThanOrEqual(1);
  });
});
