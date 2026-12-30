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
 * The metric version page's header and definition card show the version's
 * unit of measurement: the custom unit when that version's unit is Other, and
 * both sides of a unit change otherwise. Ported from
 * playwright/e2e/VersionPages/MetricVersionPage.spec.ts, whose first case
 * guards #32564 (the version header threw and the error boundary replaced the
 * page). Real page; only the network is mocked.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Metric,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import { serveVersions } from '../entity-features/entityVersions';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';

const CUSTOM_UNIT = 'Leads';
const ERROR_BOUNDARY_TITLE = 'Something went wrong';

const config = entityConfig('Metric');

const metricVersion = (version: number, fields: Partial<Metric>): Metric => ({
  ...(config.make() as Metric),
  version,
  updatedBy: ADMIN_USER.name,
  metricType: MetricType.Count,
  granularity: MetricGranularity.Day,
  ...fields,
});

const unitInfo = () => page.getByTestId('unit-of-measurement-version-info');

/** Mounts the metric at its latest version and opens `version` from the history. */
const openVersion = async (versions: Metric[], version: number) => {
  const latest = versions[versions.length - 1];
  await mountEntityPage({ ...config, make: () => latest }, ADMIN);
  const requested = serveVersions('metrics', versions);

  await userEvent.click(page.getByTestId('version-button'));
  await userEvent.click(
    page.getByTestId(`version-selector-v${version.toFixed(1)}`)
  );

  await expect.poll(currentUrl).toContain(`/versions/${version}`);
  await expect.poll(() => requested).toContain(String(version));
  await expect.element(unitInfo()).toBeVisible();

  expect(page.getByText(ERROR_BOUNDARY_TITLE).elements()).toHaveLength(0);
};

describe('Metric version page', suiteTimeout(150_000), () => {
  // Created on Other with a custom unit, then moved to Dollars.
  const CREATED_ON_OTHER = metricVersion(0.1, {
    unitOfMeasurement: UnitOfMeasurement.Other,
    customUnitOfMeasurement: CUSTOM_UNIT,
  });
  const MOVED_TO_DOLLARS = metricVersion(0.2, {
    unitOfMeasurement: UnitOfMeasurement.Dollars,
    customUnitOfMeasurement: undefined,
    changeDescription: {
      fieldsAdded: [],
      fieldsUpdated: [
        {
          name: 'unitOfMeasurement',
          oldValue: UnitOfMeasurement.Other,
          newValue: UnitOfMeasurement.Dollars,
        },
      ],
      fieldsDeleted: [
        { name: 'customUnitOfMeasurement', oldValue: CUSTOM_UNIT },
      ],
      previousVersion: 0.1,
    },
  });

  test('the version that carries the custom unit shows it', async () => {
    await openVersion([CREATED_ON_OTHER, MOVED_TO_DOLLARS], 0.1);

    await expect.element(unitInfo()).toHaveTextContent(CUSTOM_UNIT);
    await expect
      .element(page.getByTestId('metric-type-version-info'))
      .toHaveTextContent(MetricType.Count);
    await expect
      .element(page.getByTestId('granularity-version-info'))
      .toHaveTextContent(MetricGranularity.Day);
  });

  test('the version that changes the unit shows both sides of the change', async () => {
    await openVersion([CREATED_ON_OTHER, MOVED_TO_DOLLARS], 0.2);

    await expect.element(unitInfo()).toHaveTextContent(UnitOfMeasurement.Other);
    await expect
      .element(unitInfo())
      .toHaveTextContent(UnitOfMeasurement.Dollars);
  });

  test('the version that switches to Other shows the custom unit, not the unit change', async () => {
    const onPercentage = metricVersion(0.1, {
      unitOfMeasurement: UnitOfMeasurement.Percentage,
      customUnitOfMeasurement: undefined,
    });
    const switchedToOther = metricVersion(0.2, {
      unitOfMeasurement: UnitOfMeasurement.Other,
      customUnitOfMeasurement: CUSTOM_UNIT,
      changeDescription: {
        fieldsAdded: [
          { name: 'customUnitOfMeasurement', newValue: CUSTOM_UNIT },
        ],
        fieldsUpdated: [
          {
            name: 'unitOfMeasurement',
            oldValue: UnitOfMeasurement.Percentage,
            newValue: UnitOfMeasurement.Other,
          },
        ],
        fieldsDeleted: [],
        previousVersion: 0.1,
      },
    });

    await openVersion([onPercentage, switchedToOther], 0.2);
    const definitionUnit = page.getByTestId('metric-definition-unit');

    await expect.element(unitInfo()).toHaveTextContent(CUSTOM_UNIT);
    await expect
      .element(unitInfo())
      .not.toHaveTextContent(UnitOfMeasurement.Percentage);
    await expect.element(definitionUnit).toHaveTextContent(CUSTOM_UNIT);
    await expect
      .element(definitionUnit)
      .not.toHaveTextContent(UnitOfMeasurement.Percentage);
  });
});
