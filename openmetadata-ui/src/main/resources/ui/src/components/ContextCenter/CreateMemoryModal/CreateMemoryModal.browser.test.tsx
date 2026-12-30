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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import {
  ContextMemory,
  EntityReference,
  MemoryType,
  ShareVisibility,
} from '../../../generated/entity/context/contextMemory';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import { queryClient } from '../../../queryClient';
import {
  openPicker,
  setSelected,
} from '../../../test/browser/entity-matrix/entityMatrix';
import {
  MEMORIES_API,
  memoryId,
  memoryOf,
  serveMemories,
  userRef,
} from '../../../test/browser/fixtures/contextMemories';
import { uid } from '../../../test/browser/fixtures/entities';
import { serveEntity } from '../../../test/browser/fixtures/entityPage';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { serveSearch } from '../../../test/browser/fixtures/search';
import { makeTable } from '../../../test/browser/fixtures/table';
import {
  CLASSIFICATION_TAGS,
  PERSONAL_DATA_PERSONAL,
  PII_NONE,
} from '../../../test/browser/fixtures/tags';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const OWNER = userRef(ADMIN);

const TABLE = makeTable({
  id: uid('7a1c4b2e', 1),
  displayName: 'PW Shopify Orders',
});

const TABLE_REF: EntityReference = {
  id: TABLE.id,
  type: EntityType.TABLE,
  name: TABLE.name,
  displayName: TABLE.displayName,
  fullyQualifiedName: TABLE.fullyQualifiedName,
};

// A search hit carries its entity type, which the picker reads.
const TABLE_HIT = { ...TABLE, entityType: EntityType.TABLE };

const PERSONAL_LABEL: TagLabel = {
  tagFQN: PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
  name: PERSONAL_DATA_PERSONAL.name,
  displayName: PERSONAL_DATA_PERSONAL.displayName,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

const memory = (i: number, overrides: Partial<ContextMemory> = {}) =>
  memoryOf(`memory_${i}`, OWNER, memoryId(i), overrides);

const dialog = () => page.getByTestId('memory-modal');
const row = (m: ContextMemory) => page.getByTestId(`memory-row-${m.id}`);
const titleInput = () =>
  dialog().getByTestId('memory-title-input').getByRole('textbox');
const contentInput = () =>
  dialog().getByTestId('memory-content-input').getByRole('textbox');
const button = (name: string) =>
  dialog().getByRole('button', { name, exact: true });
const picker = () => page.getByTestId('picker-popover');
const tagMenu = () => page.getByTestId('drop-down-menu');
const tagChip = (label: string) =>
  dialog().getByTestId('filter-chip').filter({ hasText: label });
const assetCard = () =>
  dialog().getByTestId('linked-asset-card').filter({
    hasText: TABLE.displayName,
  });

const scrollParent = (element: Element): HTMLElement => {
  const parent = element.parentElement as HTMLElement;

  return getComputedStyle(parent).overflowY === 'auto'
    ? parent
    : scrollParent(parent);
};

/** A scroll event is dispatched on the frame after the scroll. */
const twoFrames = () =>
  new Promise((resolve) =>
    requestAnimationFrame(() => requestAnimationFrame(resolve))
  );

const openMemoriesPage = async (memories: ContextMemory[], search = '') => {
  const served = serveMemories(ADMIN, { memories });
  await renderApp(`/context-center/memories${search}`, ADMIN.user);

  await expect
    .element(row(memories[0]), { timeout: scaled(60_000) })
    .toBeVisible();

  return served;
};

const openCreateModal = async () => {
  await userEvent.click(page.getByTestId('add-memory-btn'));

  await expect
    .element(page.getByRole('dialog', { name: 'Add Memory' }))
    .toBeVisible();
  await expect.element(contentInput()).toBeVisible();
};

const openEditModal = async (m: ContextMemory) => {
  await userEvent.click(row(m).getByTestId('edit-memory-btn'));

  await expect
    .element(page.getByRole('dialog', { name: 'Edit Memory' }))
    .toBeVisible();
  await expect.element(button('Save Changes')).toBeVisible();
};

// The picker popover can close on a re-render before the click opens it.
const openAssetPicker = () =>
  openPicker(button('Link an Asset'), picker().getByRole('textbox'));

/**
 * serveEntity applies each PATCH to the memory it serves by id and name; this
 * applies it to the list's copy too, so the list the page refetches after a
 * save shows the change. It answers nothing: serveEntity's handler, which
 * MSW tries next with its own copy of the request, records and answers it.
 */
const mirrorPatchesInList = (memories: ContextMemory[]) =>
  worker.use(
    http.patch(`${MEMORIES_API}/:id`, async ({ params, request }) => {
      const index = memories.findIndex((m) => m.id === params.id);
      if (index >= 0) {
        const ops = (await request.clone().json()) as Operation[];
        memories[index] = applyPatch(
          deepClone(memories[index]),
          ops
        ).newDocument;
      }
    })
  );

const searchedTerms = (queries: URLSearchParams[]) =>
  queries.map((query) => query.get('q'));

describe(
  'Context Center memories: the create, edit and view memory modal',
  suiteTimeout(90_000),
  () => {
    beforeEach(() => {
      queryClient.clear();
    });

    test('the Add Memory button opens an empty create form', async () => {
      await openMemoriesPage([memory(1)]);

      await openCreateModal();

      await expect.element(titleInput()).toHaveValue('');
      await expect.element(contentInput()).toHaveValue('');
      await expect.element(button('Cancel')).toBeVisible();
      await expect.element(button('Create Memory')).toBeVisible();
      await expect.element(button('Delete')).not.toBeInTheDocument();
      await expect.element(button('Edit')).not.toBeInTheDocument();
    });

    test('Create Memory is disabled until the memory has content, then creates it', async () => {
      const { creates } = await openMemoriesPage([memory(1)]);
      await openCreateModal();

      await userEvent.fill(titleInput(), 'Title without content');

      await expect.element(button('Create Memory')).toBeDisabled();

      await userEvent.fill(contentInput(), 'Valid memory content.');

      await expect.element(button('Create Memory')).toBeEnabled();

      await userEvent.click(button('Create Memory'));

      await expect
        .poll(() => creates)
        .toEqual([
          {
            name: 'title-without-content',
            title: 'Title without content',
            question: 'Valid memory content.',
            answer: 'Valid memory content.',
            shareConfig: { visibility: ShareVisibility.Private },
          },
        ]);
      await expect.element(dialog()).not.toBeInTheDocument();
    });

    test('cancelling a draft sends nothing and the reopened form is empty', async () => {
      const { creates } = await openMemoriesPage([memory(1)]);
      await openCreateModal();
      await userEvent.fill(titleInput(), 'Discard me');
      await userEvent.fill(contentInput(), 'Also discard this');

      await userEvent.click(button('Cancel'));

      await expect.element(dialog()).not.toBeInTheDocument();

      await openCreateModal();

      await expect.element(titleInput()).toHaveValue('');
      await expect.element(contentInput()).toHaveValue('');

      await networkIdle();

      expect(creates).toEqual([]);
    });

    test('Preview renders the memory as markdown', async () => {
      await openMemoriesPage([memory(1)]);
      await openCreateModal();
      await userEvent.fill(contentInput(), '**Bold text** and *italic text*');

      await userEvent.click(button('Preview'));

      await expect.element(contentInput()).not.toBeInTheDocument();
      await expect
        .element(dialog().getByText('Bold text', { exact: true }))
        .toBeVisible();

      expect(
        dialog().getByText('Bold text', { exact: true }).element().tagName
      ).toBe('STRONG');
      expect(
        dialog().getByText('italic text', { exact: true }).element().tagName
      ).toBe('EM');
    });

    test('Preview of an empty memory says there is nothing to preview', async () => {
      await openMemoriesPage([memory(1)]);
      await openCreateModal();

      await userEvent.click(button('Preview'));

      await expect
        .element(dialog().getByText('Nothing to preview'))
        .toBeVisible();
    });

    test('content shows in Preview and is kept when switching back to Edit', async () => {
      const content = '# Heading\n\nParagraph text';
      await openMemoriesPage([memory(1)]);
      await openCreateModal();
      await userEvent.fill(contentInput(), content);

      await userEvent.click(button('Preview'));

      await expect
        .element(dialog().getByRole('heading', { level: 1, name: 'Heading' }))
        .toBeVisible();

      await userEvent.click(button('Edit'));

      await expect.element(contentInput()).toHaveValue(content);
    });

    test('a team owner links to its team rather than a user', async () => {
      const team: EntityReference = {
        id: uid('7a1c4b2e', 2),
        name: 'pw_operations_team',
        displayName: 'PW Operations Team',
        type: EntityType.TEAM,
      };
      const teamOwned = memoryOf('team_memory', team, memoryId(2), {
        shareConfig: { visibility: ShareVisibility.Entity },
        updatedBy: ADMIN.user.name,
      });
      serveEntity('contextCenter/memories', teamOwned);
      await openMemoriesPage([teamOwned]);

      await userEvent.click(row(teamOwned));

      const ownerLink = dialog().getByTestId(team.name ?? '');

      await expect.element(ownerLink).toHaveTextContent(team.displayName ?? '');
      await expect
        .element(ownerLink)
        .toHaveAttribute(
          'href',
          expect.stringMatching(
            /(?:\/teams\/|#members\/teams?\/)pw_operations_team$/
          )
        );
    });

    test('cancelling an edit sends no PATCH and keeps the stored title', async () => {
      const edited = memory(3);
      const server = serveEntity('contextCenter/memories', edited);
      await openMemoriesPage([edited]);
      await openEditModal(edited);
      await userEvent.fill(titleInput(), 'This change should be discarded');

      await userEvent.click(button('Cancel'));

      await expect.element(dialog()).not.toBeInTheDocument();

      await userEvent.click(row(edited));

      await expect
        .element(dialog().getByText(edited.title ?? ''))
        .toBeVisible();
      await expect
        .element(dialog().getByText('This change should be discarded'))
        .not.toBeInTheDocument();

      await networkIdle();

      expect(server.patches).toEqual([]);
    });

    test('changing the memory type saves it as a PATCH of the type', async () => {
      const edited = memory(4, {
        memoryType: MemoryType.Note,
        shareConfig: { visibility: ShareVisibility.Shared },
      });
      const server = serveEntity('contextCenter/memories', edited);
      await openMemoriesPage([edited]);
      await openEditModal(edited);

      await userEvent.click(
        dialog().getByTestId('memory-type-select').getByRole('button')
      );
      await userEvent.click(page.getByRole('option', { name: 'FAQ' }));

      await expect
        .element(dialog().getByTestId('memory-type-select'))
        .toHaveTextContent('FAQ');

      await userEvent.click(button('Save Changes'));

      await expect.poll(() => server.patches.length).toBe(1);

      expect(server.patches[0]).toContainEqual({
        op: 'replace',
        path: '/memoryType',
        value: MemoryType.FAQ,
      });
      await expect.element(dialog()).not.toBeInTheDocument();
    });

    test('changing visibility from Shared to Private saves it and the memory shows Private', async () => {
      const edited = memory(5, {
        shareConfig: { visibility: ShareVisibility.Shared },
      });
      const server = serveEntity('contextCenter/memories', edited);
      await openMemoriesPage([edited]);
      await openEditModal(edited);

      await userEvent.click(
        dialog().getByTestId('memory-visibility-edit-button')
      );
      await userEvent.click(
        dialog().getByTestId('memory-visibility-select').getByRole('button')
      );
      await userEvent.click(page.getByRole('option', { name: 'Private' }));
      await userEvent.click(button('Save Changes'));

      await expect.poll(() => server.patches.length).toBe(1);

      expect(server.patches[0]).toContainEqual({
        op: 'replace',
        path: '/shareConfig/visibility',
        value: ShareVisibility.Private,
      });

      await expect.element(dialog()).not.toBeInTheDocument();

      await userEvent.click(row(edited));

      await expect
        .element(dialog().getByText('Only visible to you.'))
        .toBeVisible();
      await expect
        .element(dialog().getByText('Private', { exact: true }))
        .toBeVisible();
    });

    test('ticking a tag and removing another before Apply saves both changes', async () => {
      const edited = memory(9, {
        shareConfig: { visibility: ShareVisibility.Shared },
        tags: [PERSONAL_LABEL],
      });
      serveSearch({ tag: CLASSIFICATION_TAGS });
      const server = serveEntity('contextCenter/memories', edited);
      await openMemoriesPage([edited]);
      await openEditModal(edited);

      const picked = tagMenu().getByTestId(PII_NONE.fullyQualifiedName ?? '');
      await openPicker(button('Add Tag'), picked);
      await setSelected(picked, true);
      await userEvent.click(
        tagChip('Personal').getByRole('button', { name: 'Remove filter' })
      );

      await expect.element(tagMenu()).toBeVisible();
      await expect.element(tagChip('None')).toBeVisible();
      await expect.element(tagChip('Personal')).not.toBeInTheDocument();

      await userEvent.click(tagMenu().getByTestId('update-btn'));

      await expect.element(tagMenu()).not.toBeInTheDocument();

      await userEvent.click(button('Save Changes'));

      await expect.poll(() => server.patches.length).toBe(1);

      expect(server.current().tags?.map((tag) => tag.tagFQN)).toEqual([
        PII_NONE.fullyQualifiedName,
      ]);
    });

    test('the tag picker stays open when removing a tag makes its field a line shorter', async () => {
      // Each chip is too wide to share a line with the other.
      const wideTags = ['first', 'second'].map((name) => ({
        ...PERSONAL_LABEL,
        tagFQN: `PersonalData.${name}`,
        displayName: `The ${name} tag with a name that fills its line`,
      }));
      const edited = memory(10, { tags: wideTags });
      serveSearch({ tag: CLASSIFICATION_TAGS });
      serveEntity('contextCenter/memories', edited);
      await openMemoriesPage([edited]);
      await openEditModal(edited);
      const scroller = scrollParent(button('Add Tag').element());
      scroller.scrollTop = scroller.scrollHeight;
      const picked = tagMenu().getByTestId(PII_NONE.fullyQualifiedName ?? '');
      await openPicker(button('Add Tag'), picked);
      await setSelected(picked, true);
      const scrolledTo = scroller.scrollTop;

      await userEvent.click(
        tagChip('second').getByRole('button', { name: 'Remove filter' })
      );

      await expect.element(tagChip('second')).not.toBeInTheDocument();
      // The dialog scrolls back by the lost line, and a scroll closes a menu.
      await expect.poll(() => scroller.scrollTop).toBeLessThan(scrolledTo);

      await twoFrames();

      await expect.element(tagMenu()).toBeVisible();
      await expect.element(tagChip('None')).toBeVisible();
    });

    test('linking an asset while editing saves it and the row shows the asset', async () => {
      const edited = memory(6, {
        shareConfig: { visibility: ShareVisibility.Shared },
      });
      const memories = [edited];
      serveSearch({ dataAsset: [TABLE_HIT] });
      const server = serveEntity('contextCenter/memories', edited);
      await openMemoriesPage(memories);
      mirrorPatchesInList(memories);
      await openEditModal(edited);

      await openAssetPicker();
      await userEvent.fill(picker().getByRole('textbox'), TABLE.name);
      await setSelected(
        picker().getByRole('option', { name: TABLE.displayName }),
        true
      );
      await userEvent.keyboard('{Escape}');

      await expect.element(assetCard()).toBeVisible();

      await userEvent.click(button('Save Changes'));

      await expect.poll(() => server.patches.length).toBe(1);

      // compare() sees primaryEntity as a key the memory held unset, so the op is
      // `replace` rather than `add`; the server applies either.
      expect(server.patches[0]).toContainEqual(
        expect.objectContaining({ path: '/primaryEntity', value: TABLE_REF })
      );

      await expect.element(dialog()).not.toBeInTheDocument();
      await expect
        .element(row(edited).getByText(TABLE.displayName ?? ''))
        .toBeVisible();
    });

    test.each([
      [
        ShareVisibility.Shared,
        'Shared',
        'Visible only to people you share it with.',
      ],
      [ShareVisibility.Private, 'Private', 'Only visible to you.'],
      [
        ShareVisibility.Entity,
        'Entity',
        "Visible within selected entity's context.",
      ],
    ])(
      'a %s memory shows its visibility and what it means',
      async (visibility, label, description) => {
        const viewed = memory(7, { shareConfig: { visibility } });
        serveEntity('contextCenter/memories', viewed);

        await openMemoriesPage([viewed], `?memory=${viewed.name}`);

        await expect.element(dialog().getByText(description)).toBeVisible();
        await expect
          .element(dialog().getByText(label, { exact: true }))
          .toBeVisible();
      }
    );

    describe('linking an asset', () => {
      test('the link button opens the asset search with every asset listed', async () => {
        const queries = serveSearch({
          dataAsset: [TABLE_HIT],
        });
        await openMemoriesPage([memory(1)]);
        await openCreateModal();

        await openAssetPicker();

        await expect
          .element(picker().getByRole('option', { name: TABLE.displayName }))
          .toBeVisible();

        expect(searchedTerms(queries)).toEqual(['*']);
        expect(queries[0].get('index')).toBe('dataAsset');
      });

      test('typing a table name searches for it and lists it', async () => {
        const queries = serveSearch({
          dataAsset: [TABLE_HIT],
        });
        await openMemoriesPage([memory(1)]);
        await openCreateModal();
        await openAssetPicker();

        await userEvent.fill(picker().getByRole('textbox'), TABLE.name);

        await expect
          .poll(() => searchedTerms(queries))
          .toEqual(['*', `*${TABLE.name}*`]);
        await expect
          .element(picker().getByRole('option', { name: TABLE.displayName }))
          .toBeVisible();
      });

      test('ArrowDown and Enter pick the result and the memory is created with it', async () => {
        serveSearch({
          dataAsset: [TABLE_HIT],
        });
        const { creates } = await openMemoriesPage([memory(1)]);
        await openCreateModal();
        await userEvent.fill(
          contentInput(),
          'Orders are refunded within 30 days.'
        );
        await openAssetPicker();

        await expect
          .element(picker().getByRole('option', { name: TABLE.displayName }))
          .toBeVisible();

        await userEvent.keyboard('{ArrowDown}');
        await userEvent.keyboard('{Enter}');
        await userEvent.keyboard('{Escape}');

        await expect.element(picker()).not.toBeInTheDocument();
        await expect.element(assetCard()).toBeVisible();

        await userEvent.click(button('Create Memory'));

        await expect.poll(() => creates.length).toBe(1);

        expect(creates[0].primaryEntity).toEqual(TABLE_REF);
      });

      test('removing a linked asset takes it off the memory', async () => {
        const edited = memory(8, {
          shareConfig: { visibility: ShareVisibility.Shared },
          primaryEntity: TABLE_REF,
        });
        const server = serveEntity('contextCenter/memories', edited);
        await openMemoriesPage([edited]);
        await openEditModal(edited);

        await userEvent.click(
          assetCard().getByTestId('remove-linked-asset-btn')
        );

        await expect.element(assetCard()).not.toBeInTheDocument();

        await userEvent.click(button('Save Changes'));

        await expect.poll(() => server.patches.length).toBe(1);

        expect(server.patches[0]).toContainEqual({
          op: 'remove',
          path: '/primaryEntity',
        });
      });
    });
  }
);
