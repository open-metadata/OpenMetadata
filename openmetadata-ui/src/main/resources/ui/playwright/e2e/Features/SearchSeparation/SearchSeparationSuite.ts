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
 * Reusable factory for per-entity "live indexing + SearchIndexApp reindex parity" suites.
 *
 * Each suite runs two tests against the same entity instance:
 *   1. After live PATCH (Tier + Certification + classification tag + glossary term), the four
 *      Explore filters that target dedicated fields (`tier.tagFQN`,
 *      `certification.tagLabel.tagFQN`, `tags.tagFQN` for classification + glossary) match the
 *      entity.
 *   2. After a forced `recreate=true` reindex through `/api/v1/search/reindexEntities`, the
 *      same four filters still match the entity, AND the rebuilt ES doc shape preserves the
 *      separation (Tier NOT in tags[], certification on certification.tagLabel.tagFQN, etc.).
 *
 * If either path drifts — live or reindex — one of the two passes will fail.
 *
 * Adding a new entity type to the coverage matrix is a ~20-line spec that calls
 * {@link registerFilterSeparationSuite} with an entity factory.
 */

import {
  APIRequestContext,
  expect,
  Page,
  Response,
  test,
} from '@playwright/test';
import { Operation } from 'fast-json-patch';
import { migratedTo } from '../../../constant/migration';
import { SidebarItem } from '../../../constant/sidebar';
import { EntityClass } from '../../../support/entity/EntityClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../../support/tag/ClassificationClass';
import { TagClass } from '../../../support/tag/TagClass';
import { createAdminApiContext } from '../../../utils/admin';
import { redirectToHomePage } from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  clickUpdateButtonIfVisible,
  searchAndClickOnOption,
} from '../../../utils/explore';
import { sidebarClick } from '../../../utils/sidebar';

const TIER_FQN = 'Tier.Tier1';
const CERTIFICATION_FQN = 'Certification.Gold';

/**
 * Structural shape every Playwright entity class implements. We don't extend {@link EntityClass}
 * directly because {@code create} / {@code delete} / {@code patch} are declared on the concrete
 * subclasses rather than on the abstract base.
 */
export type FilterSeparationEntity = EntityClass & {
  entityResponseData: { id: string; fullyQualifiedName?: string };
  serviceResponseData?: { name?: string; displayName?: string };
  create(apiContext: APIRequestContext): Promise<unknown>;
  delete(apiContext: APIRequestContext): Promise<unknown>;
  patch(opts: {
    apiContext: APIRequestContext;
    patchData: Operation[];
  }): Promise<unknown>;
};

export interface FilterSeparationOptions {
  /** Suite label rendered in Playwright output — usually the entity-type display name. */
  suiteName: string;
  /** Reindex payload `type` — must match ENTITY_PATH values, e.g. 'dashboard', 'topic'. */
  reindexEntityType: string;
  /** Factory called once per suite to construct a fresh entity instance. */
  entityFactory: () => FilterSeparationEntity;
  /**
   * Keep the live-indexing test untagged: one entity type still runs it end to
   * end in the browser while the others rely on the Java IT.
   */
  keepLive?: boolean;
}

/**
 * Registers a `test.describe.serial` block that exercises both indexing paths for the given
 * entity factory. Tag/glossary/classification fixtures are created once in `beforeAll` and
 * torn down in `afterAll`.
 */
export function registerFilterSeparationSuite(
  options: FilterSeparationOptions
): void {
  const { suiteName, reindexEntityType, entityFactory, keepLive } = options;

  test.describe
    .serial(`${suiteName} | live + reindex filter separation`, () => {
    // Each test does entity setup + reindex + multiple ES polls + Explore UI assertions,
    // which can legitimately exceed Playwright's default 30s per-test timeout. Configure
    // both the per-test timeout (covers the actual tests) and the per-hook timeout (covers
    // beforeAll's entity create + PATCH and afterAll's teardown) explicitly rather than
    // relying on test.slow() inside a hook, which is not a supported way to extend hook
    // timeouts.
    test.describe.configure({ timeout: 180_000 });

    let entity: FilterSeparationEntity;
    const classification = new ClassificationClass();
    const classificationTag = new TagClass({
      classification: classification.data.name,
    });
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);

    test.beforeAll(async () => {
      test.setTimeout(180_000);
      const { apiContext, afterAction } = await createAdminApiContext();
      await classification.create(apiContext);
      await classificationTag.create(apiContext);
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      entity = entityFactory();
      await entity.create(apiContext);
      await applyAllFacets(apiContext, entity, classificationTag, glossaryTerm);
      await afterAction();
    });

    test.afterAll(async () => {
      test.setTimeout(180_000);
      const { apiContext, afterAction } = await createAdminApiContext();
      await entity.delete(apiContext);
      await glossaryTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await classificationTag.delete(apiContext);
      await classification.delete(apiContext);
      await afterAction();
    });

    test(
      'live indexing produces searchable separation for all four facets',
      keepLive
        ? {}
        : migratedTo.javaIT(
            'SearchFacetSeparationIT#liveIndexKeepsFacetsSeparate'
          ),
      async ({ page }) => {
        const { apiContext, afterAction } = await createAdminApiContext();
        let serviceDisplayName: string | undefined;
        try {
          ({ serviceDisplayName } = await waitForLiveIndex(apiContext, entity));
        } finally {
          await afterAction();
        }
        await redirectToHomePage(page);
        await assertAllFourFiltersWork(
          page,
          entity,
          classificationTag,
          glossaryTerm,
          serviceDisplayName
        );
      }
    );

    test(
      'SearchIndexApp recreate reindex preserves searchable separation',
      migratedTo.javaIT(
        'SearchFacetSeparationIT#recreateReindexKeepsFacetsSeparate'
      ),
      async ({ page }) => {
        // POST /api/v1/search/reindexEntities requires admin scope. createAdminApiContext fetches
        // a fresh admin JWT without opening a UI page; the test's `page` fixture handles the
        // post-reindex Explore filter UI assertions.
        const { apiContext, afterAction } = await createAdminApiContext();

        const reindexRes = await apiContext.post(
          '/api/v1/search/reindexEntities?recreate=true',
          {
            data: [
              {
                id: entity.entityResponseData.id,
                type: reindexEntityType,
                fullyQualifiedName:
                  entity.entityResponseData.fullyQualifiedName,
              },
            ],
          }
        );

        expect(reindexRes.status()).toBeLessThan(400);

        const { serviceDisplayName } =
          await assertReindexedDocPreservesSeparation(
            apiContext,
            entity,
            classificationTag,
            glossaryTerm
          );

        await afterAction();
        await redirectToHomePage(page);
        await assertAllFourFiltersWork(
          page,
          entity,
          classificationTag,
          glossaryTerm,
          serviceDisplayName
        );
      }
    );
  });
}

async function applyAllFacets(
  apiContext: APIRequestContext,
  entity: FilterSeparationEntity,
  classificationTag: TagClass,
  glossaryTerm: GlossaryTerm
): Promise<void> {
  await entity.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        path: '/tags/0',
        value: {
          name: 'Tier1',
          tagFQN: TIER_FQN,
          labelType: 'Manual',
          state: 'Confirmed',
          source: 'Classification',
        },
      },
      {
        op: 'add',
        path: '/tags/1',
        value: {
          tagFQN: classificationTag.responseData.fullyQualifiedName,
          labelType: 'Manual',
          state: 'Confirmed',
          source: 'Classification',
        },
      },
      {
        op: 'add',
        path: '/tags/2',
        value: {
          tagFQN: glossaryTerm.responseData.fullyQualifiedName,
          labelType: 'Manual',
          state: 'Confirmed',
          source: 'Glossary',
        },
      },
      {
        op: 'add',
        path: '/certification',
        value: {
          tagLabel: {
            tagFQN: CERTIFICATION_FQN,
            labelType: 'Manual',
            state: 'Confirmed',
            source: 'Classification',
          },
        },
      },
    ],
  });
}

async function waitForLiveIndex(
  apiContext: APIRequestContext,
  entity: FilterSeparationEntity
): Promise<{ serviceDisplayName?: string }> {
  let serviceDisplayName: string | undefined;

  await expect
    .poll(
      async () => {
        const res = await apiContext.get(
          `/api/v1/search/query?q=fullyQualifiedName:%22${encodeURIComponent(
            entity.entityResponseData.fullyQualifiedName ?? ''
          )}%22&index=dataAsset`
        );
        if (res.status() !== 200) {
          return undefined;
        }
        const body = await res.json();
        const source = body?.hits?.hits?.[0]?._source;
        if (source?.service?.displayName) {
          serviceDisplayName = source.service.displayName as string;
        }

        return source?.tier?.tagFQN;
      },
      {
        message: 'waiting for live indexing to propagate tier to ES',
        timeout: 60_000,
      }
    )
    .toEqual(TIER_FQN);

  return { serviceDisplayName };
}

async function assertReindexedDocPreservesSeparation(
  apiContext: APIRequestContext,
  entity: FilterSeparationEntity,
  classificationTag: TagClass,
  glossaryTerm: GlossaryTerm
): Promise<{ serviceDisplayName?: string }> {
  let serviceDisplayName: string | undefined;

  await expect
    .poll(
      async () => {
        const res = await apiContext.get(
          `/api/v1/search/query?q=fullyQualifiedName:%22${encodeURIComponent(
            entity.entityResponseData.fullyQualifiedName ?? ''
          )}%22&index=dataAsset`
        );
        if (res.status() !== 200) {
          return undefined;
        }
        const body = await res.json();
        const source = body?.hits?.hits?.[0]?._source;
        if (!source) {
          return undefined;
        }
        if (source?.service?.displayName) {
          serviceDisplayName = source.service.displayName as string;
        }

        return {
          tier: source.tier?.tagFQN,
          certification: source.certification?.tagLabel?.tagFQN,
          hasClassificationTag: (source.tags ?? []).some(
            (t: { tagFQN?: string }) =>
              t.tagFQN === classificationTag.responseData.fullyQualifiedName
          ),
          hasGlossaryTag: (source.tags ?? []).some(
            (t: { tagFQN?: string }) =>
              t.tagFQN === glossaryTerm.responseData.fullyQualifiedName
          ),
          tierNotInTagsBag: !(source.tags ?? []).some(
            (t: { tagFQN?: string }) => t.tagFQN === TIER_FQN
          ),
        };
      },
      {
        message:
          'post-reindex: tier must be on tier.tagFQN, certification on certification.tagLabel.tagFQN, classification + glossary tags in tags[], Tier.* must NOT leak into tags[]',
        timeout: 60_000,
      }
    )
    .toEqual({
      tier: TIER_FQN,
      certification: CERTIFICATION_FQN,
      hasClassificationTag: true,
      hasGlossaryTag: true,
      tierNotInTagsBag: true,
    });

  return { serviceDisplayName };
}

type ExploreFacet = { label: string; key: string; value: string };

const isExploreResult = (response: Response) => {
  const url = new URL(response.url());

  return (
    response.request().method() === 'GET' &&
    url.pathname === '/api/v1/search/query' &&
    url.searchParams.get('index') === 'dataAsset' &&
    Number(url.searchParams.get('size')) > 0
  );
};

const containsFacet = (query: unknown, facet: ExploreFacet): boolean => {
  if (!query || typeof query !== 'object') {
    return false;
  }

  return Object.entries(query).some(
    ([key, value]) =>
      (key === facet.key && value === facet.value.toLowerCase()) ||
      containsFacet(value, facet)
  );
};

async function applyExploreFacet(page: Page, facet: ExploreFacet) {
  const dropdown = page.getByTestId(`search-dropdown-${facet.label}`);
  await dropdown.click();
  const result = page.waitForResponse((response) => {
    if (!isExploreResult(response)) {
      return false;
    }
    const query = new URL(response.url()).searchParams.get('query_filter');

    return containsFacet(JSON.parse(query ?? '{}'), facet);
  });

  await searchAndClickOnOption(page, facet, true);
  await clickUpdateButtonIfVisible(page);
  const response = await result;
  expect(response.status(), response.url()).toBe(200);
  // FilterSelect (#33021) is non-modal and owns its own dismissal: its
  // pointerdown handler returns early for anything inside the trigger, so
  // clicking the trigger again cannot close an open popover. Escape is the
  // affordance it listens for. In staged mode the Update click above has
  // already closed it, hence the guard.
  if (await page.getByTestId('search-input').isVisible()) {
    await page.keyboard.press('Escape');
  }
  await expect(page.getByTestId('search-input')).toBeHidden();

  return response;
}

async function clearExploreFacets(page: Page) {
  const result = page.waitForResponse(
    (response) =>
      isExploreResult(response) &&
      !new URL(response.url()).searchParams.has('query_filter')
  );
  await page.getByTestId('clear-all-chips').click();
  const response = await result;
  expect(response.status(), response.url()).toBe(200);
  await expect(page.getByTestId('clear-all-chips')).toBeHidden();
}

async function assertAllFourFiltersWork(
  page: Page,
  entity: FilterSeparationEntity,
  classificationTag: TagClass,
  glossaryTerm: GlossaryTerm,
  serviceDisplayName?: string
): Promise<void> {
  const svcData = entity.serviceResponseData;
  const serviceName =
    serviceDisplayName || svcData?.displayName || svcData?.name;
  const classificationFacet = {
    label: 'Tag',
    key: 'tags.tagFQN',
    value: classificationTag.responseData.fullyQualifiedName,
  };
  const serviceFacet = serviceName
    ? {
        label: 'Service',
        key: 'service.displayName.keyword',
        value: serviceName,
      }
    : undefined;
  const sharedFacets: ExploreFacet[] = [
    { label: 'Tier', key: 'tier.tagFQN', value: TIER_FQN },
    {
      label: 'Certification',
      key: 'certification.tagLabel.tagFQN',
      value: CERTIFICATION_FQN,
    },
  ];
  const uniqueFacets: ExploreFacet[] = [
    classificationFacet,
    {
      label: 'Tag',
      key: 'tags.tagFQN',
      value: glossaryTerm.responseData.fullyQualifiedName,
    },
  ];
  const card = page.getByTestId(
    `table-data-card_${entity.entityResponseData.fullyQualifiedName}`
  );

  // Each filter starts from an empty selection on the same Explore page.
  // Revisiting the entity between facets needlessly reloads the application.
  await sidebarClick(page, SidebarItem.EXPLORE);
  await waitForAllLoadersToDisappear(page);
  if (serviceFacet) {
    await applyExploreFacet(page, serviceFacet);
    await expect(card).toBeVisible();
    await clearExploreFacets(page);
  }
  for (const facet of [...sharedFacets, ...uniqueFacets]) {
    // Shared tiers/certifications need a unique base to keep this entity on
    // page one alongside other tests. Unique tags can be checked alone.
    const baseFacet =
      serviceFacet ??
      (sharedFacets.includes(facet) ? classificationFacet : undefined);
    if (baseFacet) {
      await applyExploreFacet(page, baseFacet);
    }
    const response = await applyExploreFacet(page, facet);
    const body = await response.json();
    expect(body.hits.hits.map((hit: { _id: string }) => hit._id)).toContain(
      entity.entityResponseData.id
    );
    await expect(card).toBeVisible();
    await clearExploreFacets(page);
  }
}
