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
 * The Refresh card in the data model page's default layout: at the top of
 * the right column on every Power BI semantic model, on another connector's
 * model only once it reports a schedule, and with no empty slot otherwise.
 * Luxon's zone and clock are pinned so the next refresh reads the same on
 * every runner.
 */
import { Settings, Zone } from 'luxon';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  DashboardDataModel,
  DashboardServiceType,
  DataModelType,
} from '../../../generated/entity/data/dashboardDataModel';
import {
  RefreshSchedule,
  RefreshScheduleKind,
  Weekday,
} from '../../../generated/type/refreshSchedule';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { makeDashboardDataModel } from '../fixtures/dataAssets';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';

// Monday 21 December 2026, 10:28 UTC.
const NOW = Date.UTC(2026, 11, 21, 10, 28);
const REFRESHED_AT = Date.UTC(2026, 11, 7, 13, 42);

const DAILY_AT_15_28: RefreshSchedule = {
  kind: RefreshScheduleKind.DataRefresh,
  enabled: true,
  days: Object.values(Weekday),
  times: ['15:28'],
  timezone: 'UTC',
  sourceTimezone: 'UTC',
};

const POWER_BI = {
  serviceType: DashboardServiceType.PowerBI,
  dataModelType: DataModelType.PowerBIDataModel,
};

const card = () => page.getByTestId('KnowledgePanel.RefreshSchedule');
const dataProducts = () => page.getByTestId('KnowledgePanel.DataProducts');

const openDataModel = async (fields: Partial<DashboardDataModel>) => {
  const config = entityConfig('DashboardDataModel');
  await mountEntityPage(
    { ...config, make: () => ({ ...config.make(), ...fields }) },
    ADMIN
  );

  await expect.element(dataProducts()).toBeVisible();
};

const top = (locator: ReturnType<typeof page.getByTestId>) =>
  locator.element().getBoundingClientRect().top;

const headerName = () => page.getByTestId('entity-header-display-name');

const visitInApp = (url: string) => {
  globalThis.history.pushState(null, '', url);
  globalThis.dispatchEvent(new PopStateEvent('popstate'));
};

describe('Refresh card on the data model page', suiteTimeout(120_000), () => {
  let zone: Zone;
  let now: () => number;

  beforeEach(() => {
    zone = Settings.defaultZone;
    now = Settings.now;
    Settings.defaultZone = 'UTC';
    Settings.now = () => NOW;
  });

  afterEach(() => {
    Settings.defaultZone = zone;
    Settings.now = now;
  });

  test('shows a Power BI schedule above Data Products', async () => {
    await openDataModel({
      ...POWER_BI,
      refreshSchedules: [DAILY_AT_15_28],
      lifeCycle: { updated: { timestamp: REFRESHED_AT } },
    });

    await expect.element(card().getByText('Refresh schedule')).toBeVisible();
    await expect.element(card().getByText('Every day at 15:28')).toBeVisible();
    await expect.element(card().getByText('On', { exact: true })).toBeVisible();
    await expect
      .element(card().getByTestId('next-refresh'))
      .toHaveTextContent('Next refreshin 5 hoursDec 21, 03:28 PM UTC+00:00');
    await expect
      .element(card().getByTestId('last-successful-refresh'))
      .toHaveTextContent('Last successful refresh13 days ago');
    await expect.poll(() => top(card()) < top(dataProducts())).toBe(true);
  });

  test('gives the exact time of the last refresh on hover', async () => {
    await openDataModel({
      ...POWER_BI,
      refreshSchedules: [DAILY_AT_15_28],
      lifeCycle: { updated: { timestamp: REFRESHED_AT } },
    });

    // react-aria opens a tooltip on hover only once the page has had a
    // pointer press, so press on the row's label first.
    await userEvent.click(card().getByText('Last successful refresh'));
    await userEvent.hover(card().getByText('13 days ago'));

    await expect
      .element(page.getByRole('tooltip'))
      .toHaveTextContent('Dec 07, 2026, 01:42 PM UTC+00:00');
  });

  test('reads "Not reported" on a Power BI model with no schedule', async () => {
    await openDataModel(POWER_BI);

    await expect
      .element(card().getByTestId('next-refresh'))
      .toHaveTextContent('Not reportedNo refresh data from Power BI');

    expect(
      card().getByTestId('last-successful-refresh').elements()
    ).toHaveLength(0);
  });

  test('shows another connector’s schedule without a last refresh', async () => {
    await openDataModel({
      refreshSchedules: [DAILY_AT_15_28],
      lifeCycle: { updated: { timestamp: REFRESHED_AT } },
    });

    await expect.element(card().getByText('Every day at 15:28')).toBeVisible();

    expect(
      card().getByTestId('last-successful-refresh').elements()
    ).toHaveLength(0);
  });

  test('leaves no slot on another connector’s model without a schedule', async () => {
    await openDataModel({});

    await expect.element(card()).not.toBeInTheDocument();
    // Data Products moves up into the row the card would have taken.
    await expect
      .poll(() => top(dataProducts()))
      .toBe(top(page.getByTestId('KnowledgePanel.LeftPanel')));
  });

  // Going back serves the first model from the query cache, so the page shows
  // no skeleton and keeps its widget state unless it is keyed to the model.
  test('shows the card again on going back from a model that hides it', async () => {
    await openDataModel({
      ...POWER_BI,
      displayName: 'Power BI model',
      refreshSchedules: [DAILY_AT_15_28],
    });
    const tableauModel: DashboardDataModel = {
      ...makeDashboardDataModel(),
      id: uid('dad0a0de', 1),
      name: 'pw_tableau_model',
      fullyQualifiedName: 'pw_dashboard_service.model.pw_tableau_model',
      displayName: 'Tableau model',
      serviceType: DashboardServiceType.Tableau,
      dataModelType: DataModelType.TableauDataModel,
    };
    worker.use(
      http.get(
        `/api/v1/dashboard/datamodels/name/${tableauModel.fullyQualifiedName}`,
        () => HttpResponse.json(tableauModel)
      )
    );

    await expect.element(card()).toBeVisible();

    visitInApp(`/dashboardDataModel/${tableauModel.fullyQualifiedName}`);

    await expect.element(headerName()).toHaveTextContent('Tableau model');
    await expect.element(card()).not.toBeInTheDocument();

    globalThis.history.back();

    await expect.element(headerName()).toHaveTextContent('Power BI model');
    await expect.element(card().getByText('Every day at 15:28')).toBeVisible();
  });
});
