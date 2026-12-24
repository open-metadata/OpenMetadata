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
 * A field table sorted client side by its Name and Type headers, with a tag
 * filter that outlives a sort and goes with "Clear filters". The Worksheet
 * schema stands for the field tables that share the tag filter hook.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Column, DataType } from '../../../generated/entity/data/worksheet';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { makeWorksheet } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { PII_NONE } from '../fixtures/tags';
import { scaled, suiteTimeout } from '../timeouts';

const WORKSHEET = makeWorksheet();
const FQN = WORKSHEET.fullyQualifiedName ?? '';

const PII_TAG = {
  tagFQN: PII_NONE.fullyQualifiedName ?? '',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

/** In source order: [name, data type, tagged]. */
const FIELDS: [string, DataType, boolean][] = [
  ['zeta', DataType.Varchar, true],
  ['alpha', DataType.Int, false],
  ['mike', DataType.Boolean, true],
  ['bravo', DataType.Date, false],
];

const COLUMNS: Column[] = FIELDS.map(([name, dataType, tagged], i) => ({
  name,
  dataType,
  dataTypeDisplay: i % 2 ? dataType.toLowerCase() : undefined,
  fullyQualifiedName: `${FQN}.${name}`,
  ordinalPosition: i + 1,
  tags: tagged ? [PII_TAG] : [],
}));

const shownNames = () =>
  page
    .getByRole('row')
    .elements()
    .map((row) => row.getAttribute('data-row-key'))
    .filter((key): key is string => Boolean(key?.startsWith(`${FQN}.`)))
    .map((key) => key.slice(FQN.length + 1));

const header = (name: string) =>
  page.getByRole('columnheader', { name, exact: true });

describe('Field table sort and clear filters', suiteTimeout(120_000), () => {
  beforeEach(async () => {
    await mountEntityPage(
      {
        ...entityConfig('Worksheet'),
        make: () => ({ ...WORKSHEET, columns: COLUMNS }),
      },
      ADMIN
    );

    await expect
      .poll(shownNames, { timeout: scaled(60_000) })
      .toEqual(['zeta', 'alpha', 'mike', 'bravo']);
  }, scaled(90_000));

  test('the Name header sorts ascending, then descending', async () => {
    await userEvent.click(header('Name'));

    await expect.poll(shownNames).toEqual(['alpha', 'bravo', 'mike', 'zeta']);

    await userEvent.click(header('Name'));

    await expect.poll(shownNames).toEqual(['zeta', 'mike', 'bravo', 'alpha']);
  });

  test('the Type header sorts by the shown data type', async () => {
    await userEvent.click(header('Type'));

    await expect.poll(shownNames).toEqual(['mike', 'bravo', 'alpha', 'zeta']);
  });

  test('a tag filter survives a sort and Clear filters removes it', async () => {
    await expect
      .element(page.getByTestId('clear-all-filters'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Filter Tags' }));
    await userEvent.click(page.getByText('PII None'));

    await expect.poll(shownNames).toEqual(['zeta', 'mike']);

    await userEvent.keyboard('{Escape}');
    await userEvent.click(header('Type'));

    await expect.poll(shownNames).toEqual(['mike', 'zeta']);

    await userEvent.click(page.getByTestId('clear-all-filters'));

    await expect.poll(shownNames).toEqual(['mike', 'bravo', 'alpha', 'zeta']);
    await expect
      .element(page.getByTestId('clear-all-filters'))
      .not.toBeInTheDocument();
  });

  test('Select all in a header filter picks every option and clears them again', async () => {
    await userEvent.click(page.getByRole('button', { name: 'Filter Tags' }));
    await userEvent.click(page.getByText('Select all', { exact: true }));

    await expect.poll(shownNames).toEqual(['zeta', 'mike']);

    await userEvent.click(page.getByText('Select all', { exact: true }));

    await expect.poll(shownNames).toEqual(['zeta', 'alpha', 'mike', 'bravo']);
  });
});
