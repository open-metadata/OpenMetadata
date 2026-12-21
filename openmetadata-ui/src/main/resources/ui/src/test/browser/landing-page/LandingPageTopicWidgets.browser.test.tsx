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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageTopicWidgets.spec.ts:
 * the landing page's Topics section. A card collapses from its header, Collapse
 * all closes every card and flips to Expand all, and the list view stacks the
 * cards into one column. Real page; only the network is mocked.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { scaled, suiteTimeout } from '../timeouts';
import { openLandingPage, serveLandingPage, widgetCell } from './landingPage';

// `TopicKey` in src/components/MyData/Widgets/Common/TopicWidget/topics.types.ts.
// The card's test id is keyed by topic; its grid cell by the layout key.
const TEAM_ACTIVITY = {
  layoutKey: 'KnowledgePanel.ActivityFeed',
  topicKey: 'teamActivity',
};
const PLATFORM_HEALTH = {
  layoutKey: 'KnowledgePanel.PlatformHealth',
  topicKey: 'platformHealth',
};
const DATA_ESTATE = {
  layoutKey: 'KnowledgePanel.DataEstate',
  topicKey: 'dataEstate',
};

const topicCard = (topicKey: string) =>
  page.getByTestId(`topic-card-${topicKey}`);

/** The Collapse all / Expand all button's label. */
const toggleAllLabel = () =>
  page.getByTestId('toggle-all-widgets').element().textContent?.trim();

const toggleOf = (layoutKey: string) =>
  page.getByTestId(`toggle-widget-${layoutKey}`);

/** Opens the landing page and waits for `topicKeys`' cards to mount. */
const openWithCards = async (...topicKeys: string[]) => {
  serveLandingPage();
  await openLandingPage();

  await expect.element(page.getByTestId('topics-to-catch-up-on')).toBeVisible();

  for (const topicKey of topicKeys) {
    await expect
      .element(topicCard(topicKey), { timeout: scaled(30_000) })
      .toBeVisible();
  }
};

/** Whether two grid cells start at the same left edge. */
const leftEdgesMatch = (first: string, second: string) => {
  const left = (key: string) =>
    Math.round(widgetCell(key).element().getBoundingClientRect().x);

  return left(first) === left(second);
};

describe('Landing page topic widgets', suiteTimeout(120_000), () => {
  test('renders the Topics section and its cards', async () => {
    await openWithCards(TEAM_ACTIVITY.topicKey);
  });

  test('collapsing a card from its header hides the body and keeps the title', async () => {
    await openWithCards(TEAM_ACTIVITY.topicKey);
    const card = topicCard(TEAM_ACTIVITY.topicKey);
    const toggle = card.getByTestId(`toggle-widget-${TEAM_ACTIVITY.layoutKey}`);
    const body = card.getByTestId(`topic-body-${TEAM_ACTIVITY.topicKey}`);

    await expect.element(toggle).toHaveAttribute('aria-expanded', 'true');
    // The body mounts once the card's activity has loaded.
    await expect.element(body, { timeout: scaled(30_000) }).toBeVisible();

    await userEvent.click(toggle);

    await expect.element(toggle).toHaveAttribute('aria-expanded', 'false');
    // A collapsed card drops its body, or hides it.
    await expect
      .poll(() => {
        const element = body.query();

        return element === null || element.getClientRects().length === 0;
      })
      .toBe(true);
    // The header stays, so the collapsed card is still identifiable.
    await expect.element(toggle).toBeVisible();

    await userEvent.click(toggle);

    await expect.element(toggle).toHaveAttribute('aria-expanded', 'true');
    await expect.element(body).toBeVisible();
  });

  test('Collapse all closes every card and flips to Expand all', async () => {
    await openWithCards(TEAM_ACTIVITY.topicKey, DATA_ESTATE.topicKey);
    const toggleAll = page.getByTestId('toggle-all-widgets');

    await expect
      .poll(toggleAllLabel, { timeout: scaled(30_000) })
      .toBe('Collapse All');

    await userEvent.click(toggleAll);

    await expect
      .element(toggleOf(TEAM_ACTIVITY.layoutKey))
      .toHaveAttribute('aria-expanded', 'false');
    await expect
      .element(toggleOf(DATA_ESTATE.layoutKey))
      .toHaveAttribute('aria-expanded', 'false');
    await expect.poll(toggleAllLabel).toBe('Expand All');

    await userEvent.click(toggleAll);

    await expect
      .element(toggleOf(TEAM_ACTIVITY.layoutKey))
      .toHaveAttribute('aria-expanded', 'true');
    await expect
      .element(toggleOf(DATA_ESTATE.layoutKey))
      .toHaveAttribute('aria-expanded', 'true');
    await expect.poll(toggleAllLabel).toBe('Collapse All');
  });

  test('list view stacks the cards into a single column', async () => {
    await openWithCards(PLATFORM_HEALTH.topicKey, DATA_ESTATE.topicKey);
    const stacked = () =>
      leftEdgesMatch(PLATFORM_HEALTH.layoutKey, DATA_ESTATE.layoutKey);

    // The default layout opens Platform Health and Data Estate side by side.
    await expect.poll(stacked).toBe(false);

    await userEvent.click(page.getByTestId('topics-list-view'));

    await expect.poll(stacked).toBe(true);

    await userEvent.click(page.getByTestId('topics-grid-view'));

    await expect.poll(stacked).toBe(false);
  });
});
