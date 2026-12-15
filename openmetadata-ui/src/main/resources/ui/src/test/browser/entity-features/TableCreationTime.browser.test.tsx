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
 * The table header's "Created Time" property shows lifeCycle.created, and is
 * left out when the source reported none or sent the year-0001 placeholder.
 * Ported from playwright/e2e/Pages/TableCreationTime.spec.ts; that the server
 * drops the placeholder on write is BaseEntityIT's
 * patch_entityLifeCyclePlaceholderTimestampIsDropped.
 */
import { Settings } from 'luxon';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';

const CREATED_TIMESTAMP = Date.UTC(2021, 0, 1);
// What older ingestion clients send for a source with no creation time
// (ADR:2026-10-29-lifecycle-timestamps-before-the-epoch-are-dropped-on-write).
const PLACEHOLDER_TIMESTAMP = -62135596800000;
const ACCESSED_TIMESTAMP = 1695059900000;

const metadata = () => page.getByTestId('data-asset-header-metadata');

const openTableHeader = async (lifeCycle?: object) => {
  const config = entityConfig('Table');
  await mountEntityPage(
    { ...config, make: () => ({ ...config.make(), lifeCycle }) },
    ADMIN
  );
  await userEvent.click(metadata().getByTestId('header-properties-toggle'));

  await expect
    .element(metadata().getByTestId('header-properties-toggle'))
    .toHaveAttribute('aria-expanded', 'true');
};

const createdTimeShown = () =>
  metadata().getByTestId('table-created-time').elements();

describe(
  'Table source creation time in the entity header',
  suiteTimeout(120_000),
  () => {
    const zone = Settings.defaultZone;

    beforeEach(() => {
      Settings.defaultZone = 'UTC';
    });

    afterEach(() => {
      Settings.defaultZone = zone;
    });

    test('shows the created time when the source reported one', async () => {
      await openTableHeader({ created: { timestamp: CREATED_TIMESTAMP } });

      await expect
        .element(metadata().getByTestId('header-property-createdTime'))
        .toHaveTextContent('Created Time');
      await expect
        .element(metadata().getByTestId('table-created-time'))
        .toHaveTextContent('Jan 01, 2021, 12:00 AM');
    });

    test('omits the created time when the source reported none', async () => {
      await openTableHeader();

      // The source-update row is always listed, so its presence shows the
      // expanded properties have rendered before the absence is checked.
      await expect
        .element(metadata().getByTestId('header-property-sourceUpdatedAt'))
        .toBeVisible();
      expect(createdTimeShown()).toHaveLength(0);
    });

    test('omits the year-0001 placeholder created time', async () => {
      await openTableHeader({
        created: { timestamp: PLACEHOLDER_TIMESTAMP },
        accessed: { timestamp: ACCESSED_TIMESTAMP },
      });

      await expect
        .element(metadata().getByTestId('header-property-sourceUpdatedAt'))
        .toBeVisible();
      expect(createdTimeShown()).toHaveLength(0);
    });
  }
);
