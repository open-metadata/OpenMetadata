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
 * The Data Observability tab of a tag, a glossary term and a domain: it
 * embeds the Data Quality dashboard scoped to the entity, hides the filter
 * that would repeat that scope, and is absent from the version view. Which
 * test cases the scope counts is TestSuiteResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../../generated/entity/data/glossaryTerm';
import { Domain } from '../../../../generated/entity/domains/domain';
import { DataQualityReportRequest } from '../../../../generated/tests/dataQualityReportBatchRequest';
import { serveEmptySearch } from '../../domains/domainPage';
import { servePickers } from '../../entity-matrix/entityMatrix';
import { DOMAINS } from '../../fixtures/domains';
import { uid } from '../../fixtures/entities';
import { serveEntity } from '../../fixtures/entityPage';
import { ADMIN } from '../../fixtures/personas';
import { glossaryOf, serveGlossaryPage } from '../../glossary/glossaryPage';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderApp } from '../../renderWithApp';
import {
  classificationOf,
  openTagPage,
  serveTagPage,
  tagOf,
} from '../../tags/tagPage';
import { scaled, suiteTimeout } from '../../timeouts';
import {
  pieChart,
  PIE_CHARTS,
  serveDashboardReports,
  waitForWidgets,
} from './dashboard';

const CLASSIFICATION = classificationOf('PwObservability', 4);
const TAG = tagOf(CLASSIFICATION, 'PwObserved', 4);

const GLOSSARY = glossaryOf('PW_Observability_Glossary', 31);
const TERM: GlossaryTerm = {
  id: uid('7c2e3fa0', 1),
  name: 'PW_Observed_Term',
  displayName: 'PW_Observed_Term',
  fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.PW_Observed_Term`,
  description: 'Observed term',
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
  version: 0.2,
};

const DOMAIN: Domain = { ...DOMAINS[0], version: 0.2 };

const byTestId = (id: string) => page.getByTestId(id);
const observabilityTab = () =>
  page.getByRole('tab', { name: /data observability/i });

/** Waits for the embedded dashboard's widgets and the batch they share. */
const waitForDashboard = async () => {
  await expect
    .element(byTestId('dq-dashboard-container'), { timeout: scaled(30_000) })
    .toBeVisible();

  await waitForWidgets();

  for (const id of Object.values(PIE_CHARTS)) {
    await expect.element(pieChart(id)).toBeVisible();
  }

  await networkIdle();
};

const testCaseQueries = (requests: DataQualityReportRequest[]) =>
  requests.filter(({ index }) => index === 'testCase');

/** The version history: `entity` is its only version. */
const serveVersions = (endpoint: string, entity: () => object) =>
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType: endpoint,
        versions: [JSON.stringify(entity())],
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, () =>
      HttpResponse.json(entity() as Record<string, unknown>)
    )
  );

const openVersionView = async () => {
  await userEvent.click(byTestId('version-button'));

  await expect
    .element(byTestId('versions-list-container'), { timeout: scaled(30_000) })
    .toBeVisible();

  await networkIdle();
};

describe('Tag Data Observability tab', suiteTimeout(150_000), () => {
  const openTab = async () => {
    serveTagPage(TAG, CLASSIFICATION, ADMIN);
    const reports = serveDashboardReports();
    await openTagPage(TAG, ADMIN);
    await networkIdle();

    expect(reports.requests).toEqual([]);

    await userEvent.click(observabilityTab());
    await waitForDashboard();

    return reports;
  };

  test('loads the dashboard filtered by the tag', async () => {
    const { requests } = await openTab();

    expect(testCaseQueries(requests).length).toBeGreaterThan(0);

    for (const request of testCaseQueries(requests)) {
      expect(request.q).toContain(
        JSON.stringify({ match: { 'tags.tagFQN': TAG.fullyQualifiedName } })
      );
    }
  });

  test('hides the Tag filter and keeps the Owner filter', async () => {
    await openTab();

    await expect.element(byTestId('search-dropdown-owner')).toBeVisible();

    expect(byTestId('search-dropdown-Tag').query()).toBeNull();
  });

  test('going back to Overview hides the dashboard', async () => {
    await openTab();

    await userEvent.click(page.getByRole('tab', { name: /^overview$/i }));

    await expect
      .poll(currentUrl)
      .toBe(`/tag/${TAG.fullyQualifiedName}/overview`);
    await expect
      .element(byTestId('dq-dashboard-container'))
      .not.toBeInTheDocument();
  });
});

describe('Glossary term Data Observability tab', suiteTimeout(150_000), () => {
  const openTerm = async () => {
    serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: TERM.name }] }]);
    const server = serveEntity('glossaryTerms', TERM);
    serveVersions('glossaryTerms', () => server.current());
    const reports = serveDashboardReports();
    await renderApp(`/glossary/${TERM.fullyQualifiedName}`);

    await expect
      .element(byTestId('version-button'), { timeout: scaled(60_000) })
      .toHaveTextContent('0.2');

    await networkIdle();

    return reports;
  };

  test('loads the dashboard filtered by the term as a tag', async () => {
    const reports = await openTerm();

    await userEvent.click(observabilityTab());
    await waitForDashboard();

    expect(testCaseQueries(reports.requests).length).toBeGreaterThan(0);

    for (const request of testCaseQueries(reports.requests)) {
      expect(request.q).toContain(
        JSON.stringify({
          match: { 'tags.tagFQN': TERM.fullyQualifiedName },
        })
      );
    }
  });

  test('hides the Glossary Term filter and keeps the Owner filter', async () => {
    await openTerm();

    await userEvent.click(observabilityTab());
    await waitForDashboard();

    await expect.element(byTestId('search-dropdown-owner')).toBeVisible();

    expect(byTestId('search-dropdown-Glossary Term').query()).toBeNull();
  });

  test('the version view has no Data Observability tab', async () => {
    await openTerm();

    await expect.element(observabilityTab()).toBeVisible();

    await openVersionView();

    expect(observabilityTab().query()).toBeNull();
  });
});

describe('Domain Data Observability tab', suiteTimeout(150_000), () => {
  const openDomain = async (tab = '') => {
    serveEmptySearch();
    servePickers();
    const server = serveEntity('domains', DOMAIN);
    serveVersions('domains', () => server.current());
    worker.use(
      http.get('/api/v1/dataProducts', () => HttpResponse.json(EMPTY_LIST))
    );
    const reports = serveDashboardReports();
    await renderApp(`/domain/${DOMAIN.fullyQualifiedName}${tab}`);

    await expect
      .element(byTestId('entity-header-name'), { timeout: scaled(60_000) })
      .toHaveTextContent(DOMAIN.name);

    return reports;
  };

  test('loads the dashboard scoped to the domain', async () => {
    const { requests } = await openDomain('/data_observability');
    await waitForDashboard();

    await expect
      .element(observabilityTab())
      .toHaveAttribute('aria-selected', 'true');
    expect(requests.length).toBeGreaterThan(0);
    expect(new Set(requests.map(({ domain }) => domain))).toEqual(
      new Set([DOMAIN.fullyQualifiedName])
    );
  });

  test('shows every filter, for drilling down inside the domain', async () => {
    await openDomain('/data_observability');
    await waitForDashboard();

    for (const filter of [
      'owner',
      'Tier',
      'Certification',
      'Tag',
      'Glossary Term',
      'Data Product',
    ]) {
      await expect.element(byTestId(`search-dropdown-${filter}`)).toBeVisible();
    }
  });

  test('the version view has no Data Observability tab', async () => {
    await openDomain();
    await networkIdle();

    await expect.element(observabilityTab()).toBeVisible();

    await openVersionView();

    expect(observabilityTab().query()).toBeNull();
  });
});
