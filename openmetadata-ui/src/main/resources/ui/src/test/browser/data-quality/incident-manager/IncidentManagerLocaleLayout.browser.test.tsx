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
 * Issue #30522: a long Russian "No Severity" placeholder made the nowrap chip
 * the Severity column's width floor and pushed the Assignee column off
 * screen. The assertions are geometric on purpose; a truncation class name
 * would pass with the layout still broken.
 *
 * The app shell's left nav is not part of `renderApp`, so the page is mounted
 * beside a spacer of the nav's width (expanded 228px, collapsed 72px) in the
 * 1440px viewport, and each test first checks the table container width the
 * real shell leaves (1180px / 1336px). At 1336px the unfixed layout happens to
 * fit, so the expanded case is the one that reproduces the bug.
 */
import { ReactNode } from 'react';
import { afterAll, beforeAll, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TestCase } from '../../../../generated/tests/testCase';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import i18next from '../../../../utils/i18next/LocalUtil';
import localUtilClassBase from '../../../../utils/i18next/LocalUtilClassBase';
import {
  makeIncident,
  makeTestCase,
  serveIncidents,
} from '../../fixtures/dataQuality';
import { many } from '../../fixtures/entities';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const RU_NO_SEVERITY = 'Серьёзность отсутствует';
const VIEWPORT_WIDTH = 1440;
const NAV_WIDTH = { expanded: 228, collapsed: 72 };
const CONTAINER_WIDTH = { expanded: 1180, collapsed: 1336 };
/** The chip measures 258px unbounded and 180px capped, in both nav states. */
const CHIP_MAX_WIDTH = 182;

type Nav = keyof typeof NAV_WIDTH;

const TEST_CASES = many(4, (i) => makeTestCase(i));
/** Built without a severity, so it renders the "No Severity" placeholder. */
const NO_SEVERITY_CASE = TEST_CASES[0];

const incident = (
  testCase: TestCase,
  status: TestCaseResolutionStatusTypes,
  severity?: Severities
) => makeIncident(testCase, status, { severity });

// The reported scenario: new incidents, all unassigned and all but one
// without a severity.
const REPORTED_INCIDENTS = TEST_CASES.map((testCase, i) =>
  incident(
    testCase,
    TestCaseResolutionStatusTypes.New,
    i === 2 ? Severities.Severity3 : undefined
  )
);

// Every status label once. Kept apart from REPORTED_INCIDENTS: in Russian the
// "Assigned" pill widens the Status column by about 98px, which would confound
// the severity geometry.
const ALL_STATUS_INCIDENTS = [
  incident(TEST_CASES[0], TestCaseResolutionStatusTypes.New),
  incident(TEST_CASES[1], TestCaseResolutionStatusTypes.ACK),
  incident(
    TEST_CASES[2],
    TestCaseResolutionStatusTypes.Assigned,
    Severities.Severity3
  ),
  incident(TEST_CASES[3], TestCaseResolutionStatusTypes.Resolved),
];

const table = () => page.getByTestId('test-case-incident-manager-table');
const noSeverityRow = () =>
  table().getByRole('row').filter({ hasText: NO_SEVERITY_CASE.name });
const severityChip = () => noSeverityRow().getByTestId('severity-chip');
const severityLabel = () => severityChip().getByTestId('severity-chip-label');

const withNav = (nav: Nav) => (app: ReactNode) =>
  (
    <div style={{ display: 'flex' }}>
      <div style={{ flex: `0 0 ${NAV_WIDTH[nav]}px` }} />
      <main style={{ flex: 1, minWidth: 0 }}>{app}</main>
    </div>
  );

const openIncidentManager = async (
  nav: Nav,
  incidents: TestCaseResolutionStatus[] = REPORTED_INCIDENTS
) => {
  serveIncidents(incidents);
  await renderApp('/incident-manager', undefined, { wrap: withNav(nav) });

  await expect
    .element(severityChip(), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();
  // Every assertion is a text measurement; fallback font metrics shift
  // column widths by a few pixels.
  await document.fonts.ready;

  // Precondition, not the bug: the width the shell leaves the table.
  expect(table().element().parentElement?.clientWidth).toBe(
    CONTAINER_WIDTH[nav]
  );
};

const useLocale = (locale: string) => {
  beforeAll(async () => {
    await localUtilClassBase.loadLocales(locale);
    await i18next.changeLanguage(locale);
  });

  afterAll(async () => {
    await i18next.changeLanguage('en-US');
  });
};

const overflow = (element: Element) =>
  element.scrollWidth - element.clientWidth;

describe(
  'Incident Manager table in a long-string locale',
  suiteTimeout(120_000),
  () => {
    useLocale('ru-RU');

    test('keeps the Assignee column on screen with the Russian severity placeholder', async () => {
      await openIncidentManager('expanded');

      await expect.element(severityChip()).toHaveTextContent(RU_NO_SEVERITY);

      const assigneeCell = noSeverityRow()
        .getByTestId('assignee')
        .element()
        .closest('td');

      expect(
        Math.round(assigneeCell?.getBoundingClientRect().right ?? Infinity)
      ).toBeLessThanOrEqual(VIEWPORT_WIDTH);
    });

    test.each<Nav>(['expanded', 'collapsed'])(
      'bounds the Russian severity chip with the nav %s',
      async (nav) => {
        await openIncidentManager(nav);

        await expect.element(severityChip()).toHaveTextContent(RU_NO_SEVERITY);

        expect(
          Math.round(severityChip().element().getBoundingClientRect().width)
        ).toBeLessThanOrEqual(CHIP_MAX_WIDTH);
      }
    );

    test('keeps the full Russian severity label reachable when the chip is truncated', async () => {
      await openIncidentManager('expanded');

      await expect.element(severityLabel()).toBeVisible();

      expect(overflow(severityLabel().element())).toBeGreaterThan(0);

      // react-aria opens a tooltip on hover only once the user has used a
      // pointer on the page (interaction modality); a user who navigated here
      // has. A press on the page heading stands in for that.
      await userEvent.click(page.getByTestId('heading'));
      await userEvent.hover(severityLabel());

      await expect
        .element(page.getByRole('tooltip'))
        .toHaveTextContent(RU_NO_SEVERITY);
      // Truncation is visual only: the chip still carries the whole string.
      await expect.element(severityChip()).toHaveTextContent(RU_NO_SEVERITY);
    });

    // A guard, not a reproduction: the severity bound lives on a shared chip,
    // and moving it onto the shared pill would clip the status labels.
    test('never truncates a status chip', async () => {
      await openIncidentManager('expanded', ALL_STATUS_INCIDENTS);

      const labels = [
        ...document.querySelectorAll('[data-testid$="-status-label"]'),
      ];

      expect(labels).toHaveLength(4);
      // A label that never laid out measures 0 and would read as unclipped.
      expect(labels.filter((label) => label.clientWidth === 0)).toEqual([]);
      expect(
        labels
          .filter((label) => overflow(label) > 0)
          .map((label) => label.textContent)
      ).toEqual([]);
      // An unbounded chip must not advertise a tooltip it does not need.
      expect(labels.map((label) => label.getAttribute('title'))).toEqual([
        null,
        null,
        null,
        null,
      ]);
    });
  }
);

describe(
  'Incident Manager table in a short-string locale',
  suiteTimeout(120_000),
  () => {
    test.each<Nav>(['expanded', 'collapsed'])(
      'leaves a short severity label sized to its content with the nav %s',
      async (nav) => {
        await openIncidentManager(nav);

        await expect.element(severityLabel()).toBeVisible();

        expect(overflow(severityLabel().element())).toBe(0);
      }
    );
  }
);
