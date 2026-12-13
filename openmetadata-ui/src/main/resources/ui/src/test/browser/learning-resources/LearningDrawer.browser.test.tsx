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
 * The learning icon on a page and the drawer it opens
 * (playwright/e2e/Pages/LearningResources.spec.ts): the page asks for its
 * own resources, and a card plays inline, embeds a PDF or opens a link in a
 * new tab. That the server lists a page's active resources is
 * LearningResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { ReactNode } from 'react';
import { RouterProvider } from 'react-aria-components';
import { useHref, useNavigate } from 'react-router-dom';
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceType } from '../../../generated/entity/learning/learningResource';
import { ADMIN_USER } from '../fixtures/user';
import {
  glossaryOf,
  serveGlossaryPage,
  waitForTerms,
} from '../glossary/glossaryPage';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  learningResource,
  LearningServer,
  serveLearningResources,
} from './learningResources';

const GLOSSARY = glossaryOf('PW_Learning_Glossary', 51);

const VIDEO = learningResource('PW_Player_Resource', {
  source: {
    url: 'https://www.youtube.com/watch?v=dQw4w9WgXcQ',
    provider: 'YouTube',
  },
});
const LINK = learningResource('PW_Link_Resource', {
  resourceType: ResourceType.Link,
  source: { url: 'https://pw-docs.invalid/pw-link' },
});
const PDF = learningResource('PW_PDF_Resource', {
  resourceType: ResourceType.PDF,
  source: { url: 'https://pw-docs.invalid/pw-guide.pdf' },
});
const LINEAGE = learningResource('PW_Lineage_Resource', {
  contexts: [{ pageId: 'lineage' }],
});

/**
 * AuthenticatedApp's link bridge: react-aria resolves every link href through
 * it, and only app paths go through the router, so an external URL stays
 * absolute. renderWithApp's bridge routes every href, which turns the PDF
 * player's external link into an app path.
 */
const AppHrefs = ({ children }: { children: ReactNode }) => {
  const navigate = useNavigate();
  const useAppHref = (href: string) => {
    const resolved = useHref(href);

    return href.startsWith('/') && !href.startsWith('//') ? resolved : href;
  };

  return (
    <RouterProvider navigate={navigate} useHref={useAppHref}>
      {children}
    </RouterProvider>
  );
};

const ONBOARDING_COOKIE = 'lineageMapsOnboardingSeen';

const drawer = () => page.getByTestId('learning-drawer');
const card = (name: string) =>
  page.getByTestId(`learning-resource-card-${name}`);
const player = () => page.getByTestId('resource-player-dialog');

/** Opens the page's learning drawer once the icon has counted its resources. */
const openDrawer = async () => {
  const icon = page.getByTestId('learning-icon');

  await expect.element(icon, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(icon);

  await expect.element(drawer()).toBeVisible();
  // A press while the drawer slides in lands on a moving card and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

/** The Lineage page with nothing picked: an empty scene. */
const serveEmptyLineage = () =>
  worker.use(
    http.get('/api/v1/lineage/scene', () =>
      HttpResponse.json({
        band: 'ASSET',
        lens: 'service',
        breadcrumb: [],
        nodes: [],
        edges: [],
      })
    )
  );

const openGlossaryDrawer = async (): Promise<LearningServer> => {
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: 'PW_Term' }] }]);
  const server = serveLearningResources([VIDEO, LINK, PDF, LINEAGE]);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`, ADMIN_USER, {
    wrap: (app) => <AppHrefs>{app}</AppHrefs>,
  });
  await waitForTerms('PW_Term');
  await openDrawer();

  return server;
};

const pageIdsAsked = (server: LearningServer) =>
  server.lists.map((params) => params.get('pageId'));

afterEach(() => {
  vi.restoreAllMocks();
});

describe('Learning drawer', suiteTimeout(180_000), () => {
  test('the lineage page lists its own resources', async () => {
    serveEmptyLineage();
    const server = serveLearningResources([VIDEO, LINEAGE]);
    // The user has already dismissed the lineage map's onboarding dialog.
    document.cookie = `${ONBOARDING_COOKIE}=true; path=/`;
    try {
      await renderApp('/lineage');
      await openDrawer();
    } finally {
      document.cookie = `${ONBOARDING_COOKIE}=; path=/; max-age=0`;
    }

    await expect.element(card(LINEAGE.name)).toBeVisible();
    await expect.element(card(VIDEO.name)).not.toBeInTheDocument();

    expect(new Set(pageIdsAsked(server))).toEqual(new Set(['lineage']));
    expect(server.lists.every((p) => p.get('status') === 'Active')).toBe(true);
  });

  test('a video card opens the resource player', async () => {
    const server = await openGlossaryDrawer();

    await expect.element(card(LINEAGE.name)).not.toBeInTheDocument();

    await userEvent.click(card(VIDEO.name));

    await expect.element(player()).toBeVisible();
    await expect
      .element(
        player()
          .getByText(VIDEO.displayName ?? '')
          .first()
      )
      .toBeVisible();

    expect(new Set(pageIdsAsked(server))).toEqual(new Set(['glossary']));
  });

  test('a link card opens its page in a new tab and keeps the drawer', async () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    await openGlossaryDrawer();

    await userEvent.click(card(LINK.name));

    expect(open).toHaveBeenCalledWith(
      LINK.source.url,
      '_blank',
      'noopener,noreferrer'
    );
    await expect.element(player()).not.toBeInTheDocument();
    await expect.element(drawer()).toBeVisible();
  });

  test('a PDF card embeds the document with a link to open it', async () => {
    await openGlossaryDrawer();

    await userEvent.click(card(PDF.name));

    await expect.element(player()).toBeVisible();
    await expect
      .element(player().getByTitle(PDF.displayName ?? ''))
      .toHaveAttribute('src', PDF.source.url);
    await expect
      .element(player().getByRole('link', { name: 'Open in New Tab' }))
      .toHaveAttribute('href', PDF.source.url);
  });
});
