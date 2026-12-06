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
 * A table's tag picker saves a removal and an addition in one PATCH and
 * leaves the tag it did not touch as it was, who applied it included. That
 * the server then keeps `appliedBy` on that tag is TableResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import {
    LabelType,
    State,
    TagLabel,
    TagSource
} from '../../../generated/type/tagLabel';
import {
    entityConfig,
    mountEntityPage,
    pickTags,
    tagFqns
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { suiteTimeout } from '../timeouts';

const label = (tagFQN: string): TagLabel => ({
  tagFQN,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
  appliedBy: 'seeding-admin',
});

const KEPT = label('PII.Sensitive');
const REMOVED = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
const ADDED = PII_NONE.fullyQualifiedName ?? '';

describe('Table tag picker', suiteTimeout(150_000), () => {
  test('one save removes a tag and adds another, leaving the kept tag untouched', async () => {
    const table = entityConfig('Table');
    const { server } = await mountEntityPage(
      {
        ...table,
        make: () => ({ ...table.make(), tags: [KEPT, label(REMOVED)] }),
      },
      ADMIN
    );
    const tags = page.getByTestId('KnowledgePanel.Tags');

    await expect.element(tags.getByTestId(`tag-${REMOVED}`)).toBeVisible();

    await pickTags(
      tags.getByTestId('tags-container').getByTestId('edit-button'),
      [
        [REMOVED, false],
        [ADDED, true],
      ]
    );

    await expect.poll(() => server.patches).toHaveLength(1);

    expect(tagFqns(server.current()).sort()).toEqual([ADDED, KEPT.tagFQN]);
    expect(
      server.current().tags?.find((t) => t.tagFQN === KEPT.tagFQN)
    ).toEqual(KEPT);

    await expect.element(tags.getByTestId(`tag-${ADDED}`)).toBeVisible();
    await expect.element(tags.getByTestId(`tag-${KEPT.tagFQN}`)).toBeVisible();
    await expect
      .element(tags.getByTestId(`tag-${REMOVED}`))
      .not.toBeInTheDocument();
  });
});
