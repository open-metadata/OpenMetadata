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
 * A column tag the server refuses as mutually exclusive with the column's
 * current tag: the page shows the server's reason, closes the picker and
 * keeps showing the tag the column has. That the server refuses it is
 * ColumnResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import {
    childRow,
    ChildServer,
    entityConfig,
    mountEntityPage,
    openChildrenTab,
    tagFqns,
    toggleTag
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { withToasts } from '../session';
import { suiteTimeout } from '../timeouts';

const CONFIG = entityConfig('Table');
const FIRST = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
const SECOND = PII_NONE.fullyQualifiedName ?? '';
const REFUSAL = `Tag labels ${FIRST} and ${SECOND} are mutually exclusive and can't be assigned together`;

describe('Mutually exclusive column tags', suiteTimeout(150_000), () => {
  test('a refused tag shows the server’s reason and the column keeps its tag', async () => {
    const entity = await mountEntityPage(CONFIG, ADMIN, withToasts());
    const child = entity.child as ChildServer;
    const row = childRow(CONFIG);
    const tags = () => row().getByTestId('tags-container');
    await openChildrenTab(CONFIG);

    await toggleTag(row(), FIRST, true);

    await expect.poll(() => tagFqns(child.current())).toEqual([FIRST]);
    await expect.element(tags()).toHaveTextContent('Personal');

    const refused: string[] = [];
    worker.use(
      http.put('/api/v1/columns/name/:fqn', ({ params }) => {
        refused.push(String(params.fqn));

        return HttpResponse.json(
          { code: 400, message: REFUSAL },
          { status: 400 }
        );
      })
    );

    await toggleTag(row(), SECOND, true);

    await expect.poll(() => refused).toHaveLength(1);
    await expect.element(page.getByText(REFUSAL)).toBeVisible();
    await expect.element(tags()).toHaveTextContent('Personal');

    expect(tags().getByTestId(`tag-${SECOND}`).query()).toBeNull();
    expect(tagFqns(child.current())).toEqual([FIRST]);
  });
});
