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
 * The page side of playwright/e2e/VersionPages/ServiceEntityVersionPage.spec.ts:
 * the version button of each service (and database, schema, API collection)
 * opens its latest version, which marks what that version changed: the domain,
 * description and tags the spec patches in, then the owner and tier, and a
 * soft-deleted entity's last version shows it deleted. The history is served
 * as EntityRepository records it; that a write bumps the version and records
 * the change is the server's job and is not claimed here.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ChangeDescription } from '../../../generated/entity/type';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import { uid } from '../fixtures/entities';
import { API_COLLECTION, serveEmptyLists } from '../fixtures/hierarchy';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { EntityLike, mountEntityPage, PageConfig } from './entityMatrix';
import { serviceConfigOf, SERVICE_LABELS } from './serviceEntity.contract';

const API_COLLECTION_CONFIG: PageConfig = {
  url: `/apiCollection/${API_COLLECTION.fullyQualifiedName}`,
  endpoint: 'apiCollections',
  make: () => API_COLLECTION as EntityLike,
  serveExtras: () => serveEmptyLists(['/api/v1/apiEndpoints']),
};

const CONFIGS: Array<[string, PageConfig]> = [
  ...SERVICE_LABELS.map(
    (label) => [label, serviceConfigOf(label)] as [string, PageConfig]
  ),
  ['ApiCollection', API_COLLECTION_CONFIG],
];

/** One entity version, as `/versions/:version` returns it. */
type Version = EntityLike & {
  version: number;
  changeDescription?: ChangeDescription;
};

const label = (tagFQN: string): TagLabel => ({
  tagFQN,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
});
const TAGS = [label('PersonalData.SpecialCategory'), label('PII.Sensitive')];
const TIER = label('Tier.Tier1');
const DESCRIPTION = 'Description for newly added service';
const DOMAIN = {
  id: uid('6b1d2c3e', 1),
  type: 'domain',
  name: 'pw_version_domain',
  displayName: 'PW Version Domain',
  fullyQualifiedName: 'pw_version_domain',
};
const OWNER = {
  id: uid('6b1d2c3e', 2),
  type: 'user',
  name: 'pw_version_owner',
  displayName: 'PW Version Owner',
  fullyQualifiedName: 'pw_version_owner',
};

/** The change a version records, shaped like the server's `changeDescription`. */
const changeOf = (
  previousVersion: number,
  added: Record<string, unknown>,
  updated: Record<string, [string, string]> = {}
): ChangeDescription =>
  ({
    previousVersion,
    fieldsAdded: Object.entries(added).map(([name, value]) => ({
      name,
      newValue: JSON.stringify(value),
    })),
    fieldsUpdated: Object.entries(updated).map(
      ([name, [oldValue, newValue]]) => ({ name, oldValue, newValue })
    ),
    fieldsDeleted: [],
  } as ChangeDescription);

/**
 * The spec's history: 0.2 adds the tags, description and domain it patches
 * in at setup, 0.3 the owner and the tier, and the soft delete records 0.4.
 */
const historyOf = (base: EntityLike): Version[] => {
  const v1: Version = { ...base, version: 0.1, description: '', tags: [] };
  const v2: Version = {
    ...v1,
    version: 0.2,
    tags: TAGS,
    description: DESCRIPTION,
    domains: [DOMAIN],
    changeDescription: changeOf(
      0.1,
      { tags: TAGS, domains: [DOMAIN] },
      { description: ['', DESCRIPTION] }
    ),
  };
  const v3: Version = {
    ...v2,
    version: 0.3,
    tags: [...TAGS, TIER],
    owners: [OWNER],
    changeDescription: changeOf(0.2, { owners: [OWNER], tags: [TIER] }),
  };
  const v4: Version = {
    ...v3,
    version: 0.4,
    deleted: true,
    changeDescription: {
      previousVersion: 0.3,
      fieldsAdded: [],
      fieldsUpdated: [{ name: 'deleted', oldValue: false, newValue: true }],
      fieldsDeleted: [],
    } as ChangeDescription,
  };

  return [v4, v3, v2, v1];
};

/**
 * The history at `/api/v1/<endpoint>/:id/versions`, newest first as
 * EntityRepository.listVersions returns it, and each version by number.
 * Returns the version numbers the page fetched, in order.
 */
const serveVersions = (endpoint: string, versions: Version[]) => {
  const fetched: string[] = [];
  // `services/databaseServices` → `databaseService`, `apiCollections` → `apiCollection`.
  const entityType = endpoint.split('/').pop()?.replace(/s$/, '');
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType,
        versions: versions.map((v) => JSON.stringify(v)),
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, ({ params }) => {
      fetched.push(String(params.version));

      return HttpResponse.json(
        versions.find((v) => String(v.version) === params.version)
      );
    })
  );

  return fetched;
};

/**
 * Mounts the entity's details page at its `latest` version. Returns the
 * version numbers the page fetches from then on.
 */
const mountAt = async (config: PageConfig, latest: number) => {
  const history = historyOf(config.make()).filter((v) => v.version <= latest);
  await mountEntityPage({ ...config, make: () => history[0] }, ADMIN);

  return serveVersions(config.endpoint, history);
};

/** Opens the `latest` version from the details page's version button. */
const openVersion = async (latest: number, fetched: string[]) => {
  const button = page.getByTestId('version-button');

  await expect.element(button).toHaveTextContent(String(latest));

  await userEvent.click(button);

  await expect.poll(currentUrl).toContain(`/versions/${latest}`);
  await expect
    .element(page.getByTestId('versions-list-container'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
  await expect.poll(() => fetched).toEqual([String(latest)]);
};

const diffAdded = (testId: string) =>
  page.getByTestId(testId).getByTestId('diff-added').first();

describe('Service entity version pages', suiteTimeout(120_000), () => {
  describe.each(CONFIGS)('%s', (_label, config) => {
    test('version 0.2 marks the added domain and description, and shows the added tags', async () => {
      await openVersion(0.2, await mountAt(config, 0.2));

      await expect.element(diffAdded('domain-link')).toBeVisible();
      await expect
        .element(diffAdded('asset-description-container'))
        .toHaveTextContent(DESCRIPTION);

      const panel = page.getByTestId('entity-right-panel');

      await expect
        .element(panel.getByTestId('tag-PersonalData.SpecialCategory'))
        .toBeVisible();
      await expect
        .element(panel.getByTestId('tag-PII.Sensitive'))
        .toBeVisible();
    });

    test('version 0.3 marks the added owner and tier', async () => {
      await openVersion(0.3, await mountAt(config, 0.3));

      await expect
        .element(diffAdded('owner-link'))
        .toHaveTextContent(OWNER.displayName);
      await expect
        .element(
          page.getByCSS('[data-testid="Tier"] > [data-testid="diff-added"]')
        )
        .toHaveTextContent('Tier1');
    });

    test('a soft-deleted entity shows deleted, and so does its version 0.4', async () => {
      const fetched = await mountAt(config, 0.4);

      await expect
        .element(page.getByTestId('deleted-badge'))
        .toHaveTextContent('Deleted');

      await openVersion(0.4, fetched);

      await expect.element(page.getByTestId('deleted-badge')).toBeVisible();
    });

    test('picking an earlier version in the history fetches and shows that version', async () => {
      const fetched = await mountAt(config, 0.4);
      await openVersion(0.4, fetched);

      // 0.4 records only the delete: once its body is shown, no domain is marked added.
      await expect.element(page.getByTestId('deleted-badge')).toBeVisible();
      await expect
        .element(page.getByTestId('domain-link').getByTestId('diff-added'))
        .not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('version-entry-v0.2'));

      await expect.poll(currentUrl).toContain('/versions/0.2');
      await expect.poll(() => fetched).toEqual(['0.4', '0.2']);
      await expect.element(diffAdded('domain-link')).toBeVisible();
    });
  });
});
