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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import { expect, test } from '../../../support/fixtures/landingPageUser';
import { redirectToHomePage } from '../../../utils/common';
import {
  LANDING_PAGE_ROOT,
  waitForLandingPageWidget,
} from '../../../utils/customizeLandingPage';

// `TopicKey` in src/components/MyData/Widgets/Common/TopicWidget/topics.types.ts.
// The card's own testid is keyed by topic; the grid cell holding it is keyed by
// the layout key, which is what `waitForLandingPageWidget` reveals.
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

test.describe(
  'Landing page topic widgets',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
      await expect(page.getByTestId(LANDING_PAGE_ROOT)).toBeVisible();
    });

    test(
      'renders the Topics section and its cards',
      migratedTo.browser(
        'src/test/browser/landing-page/LandingPageTopicWidgets.browser.test.tsx'
      ),
      async ({ page }) => {
        await expect(page.getByTestId('topics-to-catch-up-on')).toBeVisible();

        await waitForLandingPageWidget(page, TEAM_ACTIVITY.layoutKey);

        await expect(
          page.getByTestId(`topic-card-${TEAM_ACTIVITY.topicKey}`)
        ).toBeVisible();
      }
    );

    // The whole header strip is the control, not just the chevron -- a card is
    // otherwise inert and the header is what a reader aims at.
    test(
      'collapsing a card from its header hides the body and keeps the title',
      migratedTo.browser(
        'src/test/browser/landing-page/LandingPageTopicWidgets.browser.test.tsx'
      ),
      async ({ page }) => {
        await waitForLandingPageWidget(page, TEAM_ACTIVITY.layoutKey);

        const card = page.getByTestId(`topic-card-${TEAM_ACTIVITY.topicKey}`);
        const toggle = card.getByTestId(
          `toggle-widget-${TEAM_ACTIVITY.layoutKey}`
        );
        // The body, not the footer link: an empty card drops its footer for the
        // empty state, and this worker's user may well have no activity yet.
        const body = card.getByTestId(`topic-body-${TEAM_ACTIVITY.topicKey}`);

        await expect(toggle).toHaveAttribute('aria-expanded', 'true');
        await expect(body).toBeVisible();

        await toggle.click();

        await expect(toggle).toHaveAttribute('aria-expanded', 'false');
        await expect(body).toBeHidden();
        // The header survives so the collapsed card is still identifiable.
        await expect(toggle).toBeVisible();

        await toggle.click();

        await expect(toggle).toHaveAttribute('aria-expanded', 'true');
        await expect(body).toBeVisible();
      }
    );

    test(
      'Collapse all closes every card and flips to Expand all',
      migratedTo.browser(
        'src/test/browser/landing-page/LandingPageTopicWidgets.browser.test.tsx'
      ),
      async ({ page }) => {
        await waitForLandingPageWidget(page, TEAM_ACTIVITY.layoutKey);
        await waitForLandingPageWidget(page, DATA_ESTATE.layoutKey);

        const toggleAll = page.getByTestId('toggle-all-widgets');
        const activityToggle = page.getByTestId(
          `toggle-widget-${TEAM_ACTIVITY.layoutKey}`
        );
        const estateToggle = page.getByTestId(
          `toggle-widget-${DATA_ESTATE.layoutKey}`
        );

        await toggleAll.click();

        await expect(activityToggle).toHaveAttribute('aria-expanded', 'false');
        await expect(estateToggle).toHaveAttribute('aria-expanded', 'false');

        await toggleAll.click();

        await expect(activityToggle).toHaveAttribute('aria-expanded', 'true');
        await expect(estateToggle).toHaveAttribute('aria-expanded', 'true');
      }
    );

    test(
      'list view stacks the cards into a single column',
      migratedTo.browser(
        'src/test/browser/landing-page/LandingPageTopicWidgets.browser.test.tsx'
      ),
      async ({ page }) => {
        await waitForLandingPageWidget(page, PLATFORM_HEALTH.layoutKey);
        await waitForLandingPageWidget(page, DATA_ESTATE.layoutKey);

        const healthCell = page.getByTestId(PLATFORM_HEALTH.layoutKey);
        const estateCell = page.getByTestId(DATA_ESTATE.layoutKey);
        const leftEdgesMatch = async () => {
          const health = await healthCell.boundingBox();
          const estate = await estateCell.boundingBox();

          return health && estate
            ? Math.round(health.x) === Math.round(estate.x)
            : undefined;
        };

        // Grid: the default layout opens on Platform Health and Data Estate side
        // by side (x 0 and x 1 of the first row), so their left edges differ.
        await expect.poll(leftEdgesMatch).toBe(false);

        await page.getByTestId('topics-list-view').click();

        await expect.poll(leftEdgesMatch).toBe(true);

        await page.getByTestId('topics-grid-view').click();

        await expect.poll(leftEdgesMatch).toBe(false);
      }
    );
  }
);
