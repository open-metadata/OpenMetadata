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
 * The entity header shows its first six properties and the rest behind Show
 * more; an empty property the user can edit offers Add, which opens its
 * editor, and one the user cannot edit shows a dash. Real Table page, only the
 * network is mocked.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Table } from '../../../generated/entity/data/table';
import { Operation } from '../../../generated/entity/policies/policy';
import { ADMIN, DATA_CONSUMER } from '../fixtures/personas';
import { scaled, suiteTimeout } from '../timeouts';
import { entityConfig, EntityPage, mountEntityPage } from './entityMatrix';

const USAGE: Table['usageSummary'] = {
  date: new Date('2026-11-30'),
  dailyStats: { count: 4 },
  weeklyStats: { count: 20, percentileRank: 75 },
};

const HEADER_FIELD_EDITS = [
  Operation.EditTier,
  Operation.EditOwners,
  Operation.EditCertification,
];

const metadata = () => page.getByTestId('data-asset-header-metadata');
const cell = (id: string) => metadata().getByTestId(`header-property-${id}`);

describe('Entity header properties', suiteTimeout(60_000), () => {
  describe('for an admin', () => {
    let entity: EntityPage;

    beforeEach(async () => {
      const table = entityConfig('Table');
      entity = await mountEntityPage(
        {
          ...table,
          make: () => {
            // Columns is a table's seventh property, so it sits behind Show
            // more. Usage is the query usage strip, not a property.
            const withUsage = {
              ...table.make(),
              usageSummary: USAGE,
              profile: { timestamp: 1764460800000, columnCount: 12 },
            };

            return withUsage;
          },
        },
        ADMIN
      );
    }, scaled(90_000));

    test('shows six properties and the rest behind Show more', async () => {
      const toggle = metadata().getByTestId('header-properties-toggle');

      await expect.element(cell('type')).toHaveTextContent('Regular');
      await expect.element(toggle).toHaveAttribute('aria-expanded', 'false');
      await expect.element(cell('columns')).not.toBeInTheDocument();

      await userEvent.click(toggle);

      await expect.element(toggle).toHaveAttribute('aria-expanded', 'true');
      await expect.element(cell('columns')).toHaveTextContent('12');
      await expect.element(cell('usage')).not.toBeInTheDocument();

      await userEvent.click(toggle);

      await expect.element(cell('columns')).not.toBeInTheDocument();
    });

    test('lines up every Add on one line', async () => {
      await expect
        .element(cell('owners').getByRole('button', { name: /Add/ }))
        .toBeVisible();

      const addTops = [...metadata().element().querySelectorAll('button')]
        .filter((button) => button.textContent === 'Add')
        .map((button) => button.getBoundingClientRect().top);

      expect(addTops.length).toBeGreaterThan(1);
      expect(new Set(addTops).size).toBe(1);
    });

    test('sets an empty property from Add and edits it from its pencil', async () => {
      const trigger = cell('retentionPeriod').getByTestId(
        'edit-retention-period-button'
      );
      const save = async (value: string) => {
        const dialog = page.getByTestId('retention-period-modal');
        await userEvent.fill(
          dialog.getByTestId('retention-period-input'),
          value
        );
        await userEvent.click(dialog.getByTestId('save-button'));

        await expect
          .poll(() => (entity.server.current() as Table).retentionPeriod)
          .toBe(value);
      };

      await expect.element(trigger).toHaveTextContent('Add');

      await userEvent.click(trigger);
      await save('P0Y0M4D');

      await expect.element(cell('retentionPeriod')).toHaveTextContent('4 days');
      await expect.element(trigger).not.toHaveTextContent('Add');

      await userEvent.click(trigger);
      await save('P0Y0M2W');

      await expect
        .element(cell('retentionPeriod'))
        .toHaveTextContent('2 weeks');
    });
  });

  describe('with a long owner name', () => {
    const table = entityConfig('Table');
    const longTeam = {
      id: 'long-team-id',
      type: 'team',
      name: 'long-team',
      fullyQualifiedName: 'long-team',
      displayName: 'Data Consumer Team With A Really Long Name 0073c855',
    };

    beforeEach(async () => {
      await mountEntityPage(
        { ...table, make: () => ({ ...table.make(), owners: [longTeam] }) },
        ADMIN
      );
    }, scaled(90_000));

    test('keeps every value inside its cell and on one line with the others', async () => {
      await expect
        .element(cell('owners'))
        .toHaveTextContent(longTeam.displayName);

      const rows = ['domains', 'owners', 'tier'].map((id) => {
        const [label, value] =
          cell(id).element().firstElementChild?.children ?? [];

        return {
          cell: cell(id).element().getBoundingClientRect(),
          label: label.getBoundingClientRect(),
          value: value.getBoundingClientRect(),
        };
      });
      const name = cell('owners').getByTestId('owner-link').element();

      expect(name.scrollWidth).toBeGreaterThan(name.clientWidth);
      expect(name.getBoundingClientRect().right).toBeLessThanOrEqual(
        rows[1].cell.right
      );
      expect(new Set(rows.map((row) => row.label.top)).size).toBe(1);
      expect(new Set(rows.map((row) => row.value.top)).size).toBe(1);
      expect(new Set(rows.map((row) => row.value.height)).size).toBe(1);
    });
  });

  describe.each([
    [
      'EditAll allowed, tier, owner and certification edits denied',
      { allowed: [Operation.EditAll], denied: HEADER_FIELD_EDITS },
      true,
    ],
    [
      'tier, owner and certification edits allowed, EditAll denied',
      { allowed: HEADER_FIELD_EDITS, denied: [Operation.EditAll] },
      false,
    ],
  ] as const)('%s', (_title, { allowed, denied }, editAllAllowed) => {
    beforeEach(async () => {
      await mountEntityPage(entityConfig('Table'), {
        user: DATA_CONSUMER.user,
        allowed: [Operation.ViewAll, ...allowed],
        denied: [...denied],
      });
    }, scaled(90_000));

    test('offers no tier, owner or certification edit', async () => {
      // The page renders its header only once permissions arrive; the
      // description edit EditAll opens shows they did.
      await (editAllAllowed
        ? expect.element(page.getByTestId('edit-description')).toBeVisible()
        : expect
            .element(page.getByTestId('edit-description'))
            .not.toBeInTheDocument());

      await expect
        .element(page.getByTestId('edit-tier'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('edit-owner'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('edit-certification'))
        .not.toBeInTheDocument();
    });
  });

  describe('for a Data Consumer', () => {
    beforeEach(async () => {
      await mountEntityPage(entityConfig('Table'), DATA_CONSUMER);
    }, scaled(90_000));

    test('shows a dash, not Add, on a property it cannot edit', async () => {
      await expect.element(cell('retentionPeriod')).toHaveTextContent('--');
      await expect
        .element(
          cell('retentionPeriod').getByTestId('edit-retention-period-button')
        )
        .not.toBeInTheDocument();
    });
  });
});
