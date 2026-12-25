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
 * The entity header's "Updated at source" property shows lifeCycle.updated,
 * with the time zone in its tooltip, or a dash when the source reported none.
 * Ported from playwright/e2e/Pages/SourceUpdatedTime.spec.ts, which pins the
 * browser to UTC; here Luxon's default zone is pinned instead.
 */
import { Settings } from 'luxon';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  entityConfig,
  EntityLabel,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';

const SOURCE_UPDATED_AT = Date.UTC(2026, 10, 25, 1, 32);
const ASSETS: EntityLabel[] = ['Table', 'Dashboard', 'Pipeline'];

const metadata = () => page.getByTestId('data-asset-header-metadata');

const openHeader = async (label: EntityLabel, lifeCycle?: object) => {
  const config = entityConfig(label);
  await mountEntityPage(
    { ...config, make: () => ({ ...config.make(), lifeCycle }) },
    ADMIN
  );
  await userEvent.click(metadata().getByTestId('header-properties-toggle'));

  await expect
    .element(metadata().getByTestId('header-properties-toggle'))
    .toHaveAttribute('aria-expanded', 'true');
};

describe(
  'Asset source update time in the entity header',
  suiteTimeout(120_000),
  () => {
    const zone = Settings.defaultZone;

    beforeEach(() => {
      Settings.defaultZone = 'UTC';
    });

    afterEach(() => {
      Settings.defaultZone = zone;
    });

    test.each(ASSETS)(
      'shows when the %s was last updated at its source',
      async (label) => {
        await openHeader(label, { updated: { timestamp: SOURCE_UPDATED_AT } });
        const sourceUpdated = metadata().getByTestId('source-updated-at');

        await expect
          .element(metadata().getByText('Updated at source'))
          .toBeVisible();
        await expect
          .element(sourceUpdated)
          .toHaveTextContent('Nov 25, 2026, 01:32 AM');

        // React Aria opens a tooltip on hover once the page has had a pointer
        // press, which the Show more click was.
        await userEvent.hover(sourceUpdated);

        await expect
          .element(page.getByRole('tooltip'))
          .toHaveTextContent('Nov 25, 2026, 01:32 AM (UTC+00:00)');
      }
    );

    test.each(ASSETS)(
      'shows a dash when the %s source reported no update time',
      async (label) => {
        await openHeader(label);

        await expect
          .element(metadata().getByTestId('header-property-sourceUpdatedAt'))
          .toHaveTextContent('--');
        expect(
          metadata().getByTestId('source-updated-at').elements()
        ).toHaveLength(0);
      }
    );
  }
);
