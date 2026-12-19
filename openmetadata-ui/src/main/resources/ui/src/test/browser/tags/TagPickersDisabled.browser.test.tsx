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
 * The certification and tier pickers on a table's page ask only for enabled
 * tags: the certification picker searches the tag index with `disabled:
 * false`, the tier picker lists `/tags?parent=Tier&disabled=false`. Here a
 * fake server answers those requests by what they ask for, so a tag disabled
 * on its own, or every tag of a disabled classification, drops out and comes
 * back once enabled. That the index and the list honour the flag is
 * TagResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Tag } from '../../../generated/entity/classification/tag';
import { filterDocs } from '../domains/queryDsl';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { CERTIFICATIONS, TIERS } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';

const menu = () => page.getByTestId('drop-down-menu');

/** The certification picker's search over `tags`, evaluating its filter. */
const serveCertificationIndex = (tags: () => Tag[]) => {
  const filters: string[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const filter = params.get('query_filter') ?? '';
      if (params.get('index') !== 'tag' || !filter.includes('Certification')) {
        return undefined;
      }
      filters.push(filter);
      const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const hits = filterDocs(tags(), filter).filter((t) =>
        t.name.toLowerCase().includes(q)
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length },
          hits: hits.map((t) => ({ _index: 'tag', _id: t.id, _source: t })),
        },
        aggregations: {},
      });
    })
  );

  return filters;
};

/** The tier picker's list over `tags`, honouring `disabled=false`. */
const serveTierList = (tags: () => Tag[]) => {
  const lists: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/tags', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('parent') !== 'Tier') {
        return undefined;
      }
      lists.push(params);
      const data = tags().filter(
        (t) => params.get('disabled') !== 'false' || !t.disabled
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return lists;
};

/**
 * Opens a picker and waits for the request it sends on opening, so the menu
 * shows this answer rather than an earlier one.
 */
const openPicker = async (trigger: string, requests: unknown[]) => {
  const before = requests.length;
  await userEvent.click(page.getByTestId(trigger));

  await expect.element(menu()).toBeVisible();
  await expect.poll(() => requests.length).toBeGreaterThan(before);

  await networkIdle();
};

const shown = (fqn?: string) => menu().getByTestId(fqn ?? '');

// Each state opens the page afresh, as the user revisits it after the tag or
// classification is disabled or enabled again elsewhere.
describe('Pickers leave out disabled tags', suiteTimeout(150_000), () => {
  test('the certification picker asks for enabled tags and shows them again once enabled', async () => {
    const [bronze, silver, gold] = CERTIFICATIONS;
    let disabled = new Set([gold.id]);
    // After the mount, so these answer the pickers rather than its defaults.
    const entity = await mountEntityPage(entityConfig('Table'), ADMIN);
    const filters = serveCertificationIndex(() =>
      CERTIFICATIONS.map((t) => ({ ...t, disabled: disabled.has(t.id) }))
    );

    await openPicker('edit-certification', filters);

    await expect.element(shown(silver.fullyQualifiedName)).toBeVisible();
    await expect.element(shown(bronze.fullyQualifiedName)).toBeVisible();

    expect(shown(gold.fullyQualifiedName).query()).toBeNull();
    expect(JSON.parse(filters[0])).toEqual({
      query: {
        bool: {
          must: expect.arrayContaining([
            { term: { 'classification.name.keyword': 'Certification' } },
            { term: { disabled: 'false' } },
          ]),
        },
      },
    });

    // Disabling the classification disables every tag in the index.
    disabled = new Set(CERTIFICATIONS.map((t) => t.id));
    await entity.reload();
    await openPicker('edit-certification', filters);

    await expect
      .element(menu().getByText('No certifications are available'))
      .toBeVisible();

    disabled = new Set();
    await entity.reload();
    await openPicker('edit-certification', filters);

    for (const tag of CERTIFICATIONS) {
      await expect.element(shown(tag.fullyQualifiedName)).toBeVisible();
    }
  });

  test('the tier picker asks for enabled tiers and shows one again once enabled', async () => {
    const [tier1, tier2] = TIERS;
    let disabled = new Set([tier2.id]);
    const entity = await mountEntityPage(entityConfig('Table'), ADMIN);
    const lists = serveTierList(() =>
      TIERS.map((t) => ({ ...t, disabled: disabled.has(t.id) }))
    );

    await openPicker('edit-tier', lists);

    await expect.element(shown(tier1.fullyQualifiedName)).toBeVisible();

    expect(shown(tier2.fullyQualifiedName).query()).toBeNull();
    expect(lists[0].get('disabled')).toBe('false');

    disabled = new Set();
    await entity.reload();
    await openPicker('edit-tier', lists);

    await expect.element(shown(tier2.fullyQualifiedName)).toBeVisible();
  });
});
