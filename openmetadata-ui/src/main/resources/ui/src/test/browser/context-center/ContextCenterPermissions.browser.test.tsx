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
 * playwright/e2e/Features/ContextCenterPermission.spec.ts: which create,
 * upload, edit, restore and delete controls the Context Center pages show to a
 * user whose only role allows ViewAll plus one of Create, EditAll or Delete (or
 * all three) on every resource, next to the OrganizationPolicy every user
 * inherits (All when isOwner(), EditOwners on unowned data assets). The
 * matrix users get no DataConsumer role, so nothing else is granted.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { User } from '../../../generated/entity/teams/user';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { queryClient } from '../../../queryClient';
import { servePickers } from '../entity-matrix/entityMatrix';
import {
  documentRow,
  makeContextFile,
  makeFolder,
  openDocuments,
  serveDrive,
} from '../fixtures/contextFiles';
import {
  AUTHOR,
  memoryId,
  memoryOf,
  serveMemories,
} from '../fixtures/contextMemories';
import { serveEntity } from '../fixtures/entityPage';
import {
  makeArticle,
  makeQuickLink,
  servePages,
} from '../fixtures/knowledgePages';
import {
  ADMIN,
  CLAIMABLE_DATA_ASSETS,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const MATRIX_USER: User = {
  id: '0a8f0c1e-0000-4000-8000-0000000000c9',
  name: 'pw_cc_permission_user',
  displayName: 'PW CC Permission User',
  fullyQualifiedName: 'pw_cc_permission_user',
  email: 'pw_cc_permission_user@open-metadata.org',
  isAdmin: false,
  isBot: false,
  teams: [],
  roles: [],
};

/** One custom rule (`buildPermissionRule`, resources All) plus OrganizationPolicy. */
const matrixPersona = (...operations: Operation[]): Persona => ({
  user: MATRIX_USER,
  allowed: [Operation.ViewAll, ...operations],
  ifOwner: [Operation.All],
  ifNoOwnerOn: Object.fromEntries(
    CLAIMABLE_DATA_ASSETS.map((resource) => [resource, [Operation.EditOwners]])
  ),
});

const VIEW_ONLY = matrixPersona();
const CREATE_ALL = matrixPersona(Operation.Create);
const EDIT_ALL = matrixPersona(Operation.EditAll);
const DELETE_ALL = matrixPersona(Operation.Delete);
const ALL_PERMISSIONS = matrixPersona(
  Operation.Create,
  Operation.EditAll,
  Operation.Delete
);

const ADMIN_OWNER = {
  id: ADMIN.user.id,
  type: 'user',
  name: ADMIN.user.name,
};

/** Shown, or absent once the page has finished loading its permissions. */
const expectShown = (locator: Locator, shown: boolean) =>
  shown
    ? expect.element(locator).toBeVisible()
    : expect.element(locator).not.toBeInTheDocument();

const uploadButton = () => page.getByRole('button', { name: 'Upload File' });
const createButton = () => page.getByTestId('create-knowledge-page-btn');
const dialog = () => page.getByRole('dialog');

describe('Context Center permissions', suiteTimeout(120_000), () => {
  beforeEach(() => {
    // Resource and entity permissions are cached on the app's query client
    // across a file's tests; each test answers them for its own persona.
    queryClient.clear();
  });

  describe('dashboard', () => {
    test.each([
      { persona: VIEW_ONLY, label: 'view-only', creates: false },
      { persona: EDIT_ALL, label: 'editAll', creates: false },
      { persona: DELETE_ALL, label: 'deleteAll', creates: false },
      { persona: ALL_PERMISSIONS, label: 'all permissions', creates: true },
    ])(
      'a user with $label permission sees create and upload: $creates',
      async ({ persona, creates }) => {
        servePages([makeArticle(1)]);
        serveDrive({ files: [makeContextFile(1)], folders: [makeFolder(1)] });
        serveMemories(persona);

        await renderApp('/context-center/overview', persona.user);

        await expect
          .element(page.getByTestId('article-detail-card'), {
            timeout: scaled(60_000),
          })
          .toBeVisible();

        await networkIdle();

        await expectShown(createButton(), creates);
        await expectShown(uploadButton(), creates);
      }
    );
  });

  describe('articles', () => {
    const ARTICLE = makeArticle(1, { owners: [ADMIN_OWNER] });
    const QUICK_LINK = makeQuickLink(2, 'https://example.com');
    const PAGES = [ARTICLE, QUICK_LINK];

    const serveArticles = (persona: Persona) => {
      servePickers();
      const server = servePages(PAGES);
      servePersona(persona, ({ fqn, id }) => ({
        owners: PAGES.find(
          (knowledgePage) =>
            knowledgePage.fullyQualifiedName === fqn || knowledgePage.id === id
        )?.owners,
      }));
      // The bookmarks widget reads the signed-in user; the version chip, the last editor.
      worker.use(
        http.get('/api/v1/users/name/:name', () =>
          HttpResponse.json(ADMIN.user)
        ),
        http.get('/api/v1/users/:id', () => HttpResponse.json(persona.user))
      );

      return server;
    };

    const openList = async (persona: Persona) => {
      const screen = await renderApp('/context-center/articles', persona.user);

      await expect
        .element(page.getByTestId('knowledge-page-listing'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      return screen;
    };

    const openArticle = async (article: KnowledgePage, persona: Persona) => {
      await renderApp(
        `/context-center/articles/${article.fullyQualifiedName}`,
        persona.user
      );

      await expect
        .element(page.getByTestId('entity-header-display-name'), {
          timeout: scaled(60_000),
        })
        .toHaveValue(article.displayName ?? '');

      await networkIdle();
    };

    const quickLinkCard = () =>
      page
        .getByTestId('knowledge-page-listing')
        .getByTestId(`knowledge-card-${QUICK_LINK.displayName}`);

    test.each([
      { persona: EDIT_ALL, label: 'editAll', creates: false, deletes: false },
      {
        persona: ALL_PERMISSIONS,
        label: 'all permissions',
        creates: true,
        deletes: true,
      },
    ])(
      'a user with $label permission edits; creates: $creates, deletes: $deletes',
      async ({ persona, creates, deletes }) => {
        serveArticles(persona);

        const screen = await openList(persona);

        await expect.element(quickLinkCard()).toBeVisible();

        await expectShown(createButton(), creates);

        await expect
          .element(quickLinkCard().getByTestId('edit-quick-link-btn'))
          .toBeVisible();

        await expectShown(
          quickLinkCard().getByTestId('delete-quick-link-btn'),
          deletes
        );

        await screen.unmount();
        await openArticle(ARTICLE, persona);

        await expect.element(page.getByTestId('edit-domain-btn')).toBeVisible();
        await expect.element(page.getByTestId('edit-owner-btn')).toBeVisible();

        await expectShown(page.getByTestId('manage-button'), deletes);
      }
    );

    test('a ViewAll-only user cannot create or edit articles', async () => {
      serveArticles(VIEW_ONLY);

      const screen = await openList(VIEW_ONLY);

      await expect.element(quickLinkCard()).toBeVisible();

      await expectShown(createButton(), false);
      await expectShown(
        quickLinkCard().getByTestId('edit-quick-link-btn'),
        false
      );
      await expectShown(
        quickLinkCard().getByTestId('delete-quick-link-btn'),
        false
      );

      await screen.unmount();
      await openArticle(ARTICLE, VIEW_ONLY);

      const tags = page.getByTestId('tags-container');
      const glossaryTerms = page.getByTestId('glossary-container');

      await expect
        .element(page.getByTestId('entity-header-display-name'))
        .toHaveAttribute('readonly');
      await expect.element(tags).toBeVisible();
      await expect.element(glossaryTerms).toBeVisible();

      await expectShown(page.getByTestId('add-domain'), false);
      await expectShown(
        page
          .getByTestId('KnowledgePanel.DataProducts')
          .getByTestId('data-products-container')
          .getByTestId('add-data-product'),
        false
      );
      await expectShown(page.getByTestId('Add'), false);
      await expectShown(page.getByTestId('edit-owner-btn'), false);
      await expectShown(page.getByTestId('manage-button'), false);
      await expectShown(tags.getByTestId('add-tag'), false);
      await expectShown(glossaryTerms.getByTestId('add-tag'), false);
      await expectShown(page.getByTestId('related-data-assets'), false);
    });
  });

  describe('documents', () => {
    const FOLDER = makeFolder(1);
    const FILE = makeContextFile(1);

    test('a user with view-only permission sees no upload, folder or row actions, and only download in the bulk bar', async () => {
      await openDocuments(
        { files: [FILE], folders: [FOLDER] },
        undefined,
        VIEW_ONLY
      );

      await expect.element(documentRow(FILE)).toBeVisible();

      await networkIdle();

      await expectShown(uploadButton(), false);
      await expectShown(page.getByTestId('add-folder-btn'), false);
      await expectShown(documentRow(FILE).getByTestId('manage-button'), false);

      await userEvent.click(documentRow(FILE).getByTestId('document-checkbox'));

      await expect.element(page.getByTestId('bulk-download-btn')).toBeVisible();

      await expectShown(page.getByTestId('bulk-move-btn'), false);
      await expectShown(page.getByTestId('bulk-delete-btn'), false);
    });

    test('a user with all permissions sees upload, folder create and every row action', async () => {
      await openDocuments(
        { files: [FILE], folders: [FOLDER] },
        undefined,
        ALL_PERMISSIONS
      );

      await expect.element(uploadButton()).toBeVisible();
      await expect.element(page.getByTestId('add-folder-btn')).toBeVisible();

      await userEvent.click(documentRow(FILE).getByTestId('manage-button'));

      await expect.element(page.getByTestId('move-btn')).toBeVisible();
      await expect.element(page.getByTestId('delete-btn')).toBeVisible();
    });
  });

  describe('archive', () => {
    const archivedBy = (index: number, updatedBy: string) => ({
      ...makeContextFile(index, {
        name: `pw-archived-${index}.txt`,
        displayName: `pw-archived-${index}.txt`,
        updatedBy,
      }),
      deleted: true,
    });
    const archiveRow = (id: string) => page.getByTestId(`archive-row-${id}`);

    const openArchive = async (persona: Persona, archived = [] as string[]) => {
      servePersona(persona);
      const drive = serveDrive();
      archived.forEach((updatedBy, index) =>
        drive.archived.push(archivedBy(index + 1, updatedBy))
      );
      await renderApp('/context-center/archive', persona.user);

      await expect
        .element(archiveRow(drive.archived[0].id), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      return drive;
    };

    test.each([
      { persona: VIEW_ONLY, label: 'view-only', shown: false },
      { persona: CREATE_ALL, label: 'createAll', shown: false },
      { persona: ALL_PERMISSIONS, label: 'all permissions', shown: true },
    ])(
      'a user with $label permission sees restore and delete on an archived document: $shown',
      async ({ persona, shown }) => {
        const { archived } = await openArchive(persona, [ADMIN.user.name]);
        const row = archiveRow(archived[0].id);

        await expectShown(row.getByTestId('restore-btn'), shown);
        await expectShown(row.getByTestId('delete-btn'), shown);
      }
    );

    test("the created-by-me tab asks for the current user's archived documents and shows only them", async () => {
      const { archived, sent } = await openArchive(ALL_PERMISSIONS, [
        ALL_PERMISSIONS.user.name,
        ADMIN.user.name,
      ]);
      const [own, other] = archived;

      await expect.element(archiveRow(other.id)).toBeVisible();
      expect(sent.archiveLists.at(-1)?.searchParams.has('updatedBy')).toBe(
        false
      );

      await userEvent.click(page.getByRole('tab', { name: 'Created by Me' }));

      await expect
        .poll(() => sent.archiveLists.at(-1)?.searchParams.get('updatedBy'))
        .toBe(ALL_PERMISSIONS.user.name);
      await expect.element(archiveRow(other.id)).not.toBeInTheDocument();
      await expect.element(archiveRow(own.id)).toBeVisible();
    });
  });

  describe('memories', () => {
    const MEMORY = memoryOf('cc_permission_memory', AUTHOR, memoryId(1));
    const row = () => page.getByTestId(`memory-row-${MEMORY.id}`);

    const openMemory = async (persona: Persona) => {
      serveMemories(persona, { memories: [MEMORY] });
      serveEntity('contextCenter/memories', MEMORY);
      await renderApp('/context-center/memories', persona.user);

      await expect.element(row(), { timeout: scaled(60_000) }).toBeVisible();

      await networkIdle();
    };

    const expectReadOnlyModal = async () => {
      await userEvent.click(row());

      await expect
        .element(dialog().getByText(MEMORY.title ?? ''))
        .toBeVisible();
      await expect
        .element(dialog().getByRole('button', { name: 'Cancel' }))
        .toBeVisible();

      await expectShown(
        dialog().getByRole('button', { name: 'Delete', exact: true }),
        false
      );
      await expectShown(
        dialog()
          .getByRole('button', { name: 'Edit', exact: true })
          .filter({ hasText: 'Edit' }),
        false
      );
    };

    test('a user with view-only permission sees no Add Memory button, no row actions and no modal action buttons', async () => {
      await openMemory(VIEW_ONLY);

      await expectShown(page.getByTestId('add-memory-btn'), false);
      await expectShown(row().getByTestId('edit-memory-btn'), false);
      await expectReadOnlyModal();
    });

    test('a user with all permissions who does not own the memory sees the read-only banner and no edit or delete', async () => {
      await openMemory(ALL_PERMISSIONS);

      await expect.element(page.getByTestId('add-memory-btn')).toBeVisible();

      await expectShown(row().getByTestId('edit-memory-btn'), false);
      await expectReadOnlyModal();

      await expect
        .element(dialog().getByText("You can't edit this memory"))
        .toBeVisible();
    });
  });
});
