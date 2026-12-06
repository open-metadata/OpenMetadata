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
 * The tier picker on a table's page reopens on the tier the table has: after
 * it is dismissed without a pick, and after a different tier is saved, rather
 * than on a stale selection.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
    entityConfig,
    mountEntityPage,
    tagFqns
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';

const menu = () => page.getByTestId('drop-down-menu');
const option = (tier: string) => menu().getByTestId(`Tier.${tier}`);

const openTierPicker = async () => {
  await userEvent.click(page.getByTestId('edit-tier'));

  await expect.element(option('Tier1')).toBeVisible();
};

const dismissTierPicker = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
};

const expectSelected = async (selected: string, other: string) => {
  await expect.element(option(selected)).toBeChecked();
  await expect.element(option(other)).not.toBeChecked();
};

describe('Tier picker', suiteTimeout(150_000), () => {
  test('reopens on the saved tier after a dismissal and after a new tier is saved', async () => {
    const { server } = await mountEntityPage(entityConfig('Table'), ADMIN);
    const pick = async (tier: string) => {
      await openTierPicker();
      await userEvent.click(option(tier));

      await expect
        .poll(() => tagFqns(server.current()))
        .toEqual([`Tier.${tier}`]);
      await expect.element(page.getByTestId('Tier')).toHaveTextContent(tier);
      await expect.element(menu()).not.toBeInTheDocument();
    };

    await pick('Tier1');
    await openTierPicker();
    await dismissTierPicker();
    await openTierPicker();

    await expectSelected('Tier1', 'Tier2');

    await dismissTierPicker();

    expect(server.patches).toHaveLength(1);

    await pick('Tier2');
    await openTierPicker();

    await expectSelected('Tier2', 'Tier1');
  });
});
