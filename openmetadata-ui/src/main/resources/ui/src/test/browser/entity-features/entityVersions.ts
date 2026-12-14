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
 * An entity's version history, ported from
 * playwright/e2e/VersionPages/EntityVersionPages.spec.ts: the versions a
 * server records for the spec's changes (description, tags and domain in one
 * PATCH; an owner; a column display name on a table; a tier; a soft delete),
 * each with the changeDescription EntityRepository writes, and the version
 * page reading them. That the server records them is
 * BaseEntityIT#get_versionHistoryRecordsEachChange's to check.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ChangeDescription,
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/entity/data/table';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  header,
  mountEntityPage,
  USERS,
} from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { ADMIN } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';

type Versioned = EntityLike & {
  version?: number;
  updatedBy?: string;
  updatedAt?: number;
  changeDescription?: ChangeDescription;
};

const label = (tagFQN: string): TagLabel => ({
  tagFQN,
  name: tagFQN.split('.').pop(),
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
});

export const SPECIAL_CATEGORY = label('PersonalData.SpecialCategory');
export const SENSITIVE = label('PII.Sensitive');
export const TIER1 = label('Tier.Tier1');
export const DESCRIPTION = 'Description for newly added service';
export const COLUMN_DISPLAY_NAME = 'New Column Name';

const DOMAIN = {
  id: DOMAINS[0].id,
  type: 'domain',
  name: DOMAINS[0].name,
  displayName: DOMAINS[0].displayName,
  fullyQualifiedName: DOMAINS[0].fullyQualifiedName,
};
const OWNER = { ...USERS[0], type: 'user' };

const change = (
  previousVersion: number,
  changes: Partial<ChangeDescription>
): ChangeDescription => ({
  fieldsAdded: [],
  fieldsUpdated: [],
  fieldsDeleted: [],
  previousVersion,
  ...changes,
});

/**
 * The versions the spec's changes record, oldest first: each one the entity as
 * it stood, with the changeDescription against the previous one.
 */
export const versionsOf = (label: EntityLabel) => {
  const created: Versioned = {
    ...entityConfig(label).make(),
    description: undefined,
    version: 0.1,
    updatedBy: ADMIN_USER.name,
    updatedAt: 1765170000000,
  };
  const steps: ((prev: Versioned) => Partial<Versioned>)[] = [
    () => ({
      description: DESCRIPTION,
      tags: [SPECIAL_CATEGORY, SENSITIVE],
      domains: [DOMAIN],
      changeDescription: change(0.1, {
        fieldsAdded: [
          {
            name: 'tags',
            newValue: JSON.stringify([SPECIAL_CATEGORY, SENSITIVE]),
          },
          { name: 'description', newValue: DESCRIPTION },
          { name: 'domains', newValue: JSON.stringify([DOMAIN]) },
        ],
      }),
    }),
    (prev) => ({
      owners: [OWNER],
      changeDescription: change(prev.version ?? 0, {
        fieldsAdded: [{ name: 'owners', newValue: JSON.stringify([OWNER]) }],
      }),
    }),
  ];
  if (label === 'Table') {
    steps.push((prev) => {
      const [first, ...rest] = prev.columns ?? [];

      return {
        columns: [{ ...first, displayName: COLUMN_DISPLAY_NAME }, ...rest],
        changeDescription: change(prev.version ?? 0, {
          fieldsAdded: [
            {
              name: `columns.${first.name}.displayName`,
              newValue: COLUMN_DISPLAY_NAME,
            },
          ],
        }),
      };
    });
  }
  steps.push((prev) => ({
    tags: [TIER1, ...(prev.tags ?? [])],
    changeDescription: change(prev.version ?? 0, {
      fieldsAdded: [{ name: 'tags', newValue: JSON.stringify([TIER1]) }],
    }),
  }));
  steps.push((prev) => ({
    deleted: true,
    changeDescription: change(prev.version ?? 0, {
      fieldsUpdated: [{ name: 'deleted', oldValue: false, newValue: true }],
    }),
  }));

  return steps.reduce<Versioned[]>(
    (versions, step) => {
      const prev = versions[versions.length - 1];
      const version = Math.round(((prev.version ?? 0) + 0.1) * 10) / 10;

      return [
        ...versions,
        {
          ...prev,
          ...step(prev),
          version,
          updatedAt: (prev.updatedAt ?? 0) + 60_000,
        },
      ];
    },
    [created]
  );
};

const text = (version?: number) => `v${(version ?? 0).toFixed(1)}`;

/**
 * Serves `GET /<endpoint>/{id}/versions` (newest first, each version as its
 * JSON) and `/versions/{v}`, and returns the versions the page fetched. With
 * `deleted`, the last (soft-delete) version is listed only once it holds, as
 * the server records it only then.
 */
export const serveVersions = (
  endpoint: string,
  versions: Versioned[],
  deleted: () => boolean = () => true
) => {
  const requested: string[] = [];
  const listed = () => (deleted() ? versions : versions.slice(0, -1));
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType: endpoint,
        versions: [...listed()].reverse().map((v) => JSON.stringify(v)),
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, ({ params }) => {
      requested.push(String(params.version));
      const version = listed().find(
        (v) => String(v.version) === String(params.version)
      );

      return version
        ? HttpResponse.json(version)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    // The timeline links each version's author.
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
  );

  return requested;
};

const entry = (version?: number) =>
  page.getByTestId(`version-entry-${text(version)}`);

const selectVersion = async (version?: number) => {
  await userEvent.click(page.getByTestId(`version-selector-${text(version)}`));

  await expect.poll(currentUrl).toContain(`/versions/${version}`);
};

const added = (testId: string) =>
  page.getByTestId(testId).getByTestId('diff-added');

/**
 * One entity type's version history, as the spec walks it: each version's
 * summary and what it marks added, then a soft delete from the entity page
 * and the version it records.
 */
export const describeEntityVersions = (label: EntityLabel) =>
  describe(`${label} version history`, suiteTimeout(150_000), () => {
    test('marks each change in its version, and records the soft delete', async () => {
      const versions = versionsOf(label);
      const deletedVersion = versions[versions.length - 1];
      const latest = versions[versions.length - 2];
      const config = entityConfig(label);
      const entity = await mountEntityPage(
        { ...config, make: () => latest },
        ADMIN
      );
      serveVersions(
        config.endpoint,
        versions,
        () => entity.server.current().deleted === true
      );

      await userEvent.click(page.getByTestId('version-button'));

      await expect.element(entry(latest.version)).toBeVisible();

      const [, tagged, owned] = versions;
      await selectVersion(tagged.version);

      await expect
        .element(
          entry(tagged.version).getByTestId('version-change-description')
        )
        .toHaveTextContent(/description/);
      await expect.element(added('domain-link')).toBeVisible();
      await expect
        .element(
          page
            .getByTestId('asset-description-container')
            .getByTestId('diff-added')
        )
        .toBeVisible();
      for (const tag of [SPECIAL_CATEGORY, SENSITIVE]) {
        await expect
          .element(
            page
              .getByTestId('entity-right-panel')
              .getByTestId(`tag-${tag.tagFQN}`)
          )
          .toBeVisible();
      }

      await selectVersion(owned.version);

      await expect
        .element(entry(owned.version).getByTestId('version-change-description'))
        .toHaveTextContent(/owners/);
      await expect.element(added('owner-link')).toBeVisible();

      if (label === 'Table') {
        const columned = versions[3];
        const column = latest.columns?.[0].name ?? '';
        await selectVersion(columned.version);

        await expect
          .element(
            page
              .getByCSS(`[data-row-key$="${column}"]`)
              .getByTestId('diff-added')
          )
          .toHaveTextContent(COLUMN_DISPLAY_NAME);
      }

      await selectVersion(latest.version);

      await expect
        .element(
          entry(latest.version).getByTestId('version-change-description')
        )
        .toHaveTextContent(TIER1.tagFQN);
      await expect.element(added('Tier')).toBeVisible();

      // Back to the entity page, soft delete it there.
      await userEvent.click(page.getByTestId('version-button'));
      await expect.element(header()).toBeVisible();
      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(
        page
          .getByTestId('manage-dropdown-list-container')
          .getByTestId('delete-button')
      );
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect
        .poll(() => entity.server.deletes)
        .toEqual(['?hardDelete=false&recursive=true']);

      // The server records the delete as a new version.
      entity.server.replace({
        ...entity.server.current(),
        version: deletedVersion.version,
      } as EntityLike);
      await entity.reload();

      await expect
        .element(page.getByTestId('deleted-badge'))
        .toHaveTextContent('Deleted');

      await userEvent.click(page.getByTestId('version-button'));

      await expect
        .element(
          entry(deletedVersion.version).getByTestId(
            'version-change-description'
          )
        )
        .toHaveTextContent('Data Asset has been deleted');
      await expect.element(page.getByTestId('deleted-badge')).toBeVisible();
      expect(currentUrl()).toContain(`/versions/${deletedVersion.version}`);
    });
  });
