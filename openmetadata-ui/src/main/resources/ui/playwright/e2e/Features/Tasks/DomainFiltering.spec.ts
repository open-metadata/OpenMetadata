/*
 *  Copyright 2025 Collate.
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

import { APIRequestContext, Page, Response } from '@playwright/test';
import { migratedTo } from '../../../constant/migration';
import { Domain } from '../../../support/domain/Domain';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { createNewPage } from '../../../utils/common';
import {
  clearPersistedDomain,
  setPersistedDomain,
} from '../../../utils/domain';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { loginAsIsolatedAdmin } from '../../../utils/isolatedDomainUser';
import { waitForTaskListResponse } from '../../../utils/task';

test.use({ storageState: 'playwright/.auth/admin.json' });

// The navbar pick is saved on the user (defaultDomain) and applied on load, so tests switch
// domains as a throwaway admin to keep the pick out of parallel tests. Returns the task count
// the reloaded page requests; the waiter is armed only after the save.
const switchDomain = async (
  apiContext: APIRequestContext,
  page: Page,
  domain?: Domain['responseData']
) => {
  await (domain
    ? setPersistedDomain(apiContext, domain.id ?? '')
    : clearPersistedDomain(apiContext));
  const taskCount = page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      new URL(response.url()).pathname.endsWith('/api/v1/tasks/count')
  );
  await page.reload();

  return taskCount;
};

// Tasks are a work queue the navbar pick never narrows, so the count carries no domain.
const expectUnscopedTaskCount = (response: Response) => {
  expect(response.status()).toBe(200);
  expect(new URL(response.url()).searchParams.get('domain')).toBeNull();
};

test.describe('Domain Filtering - Tasks Refetch on Domain Switch', () => {
  const domainA = new Domain();
  const domainB = new Domain();
  const tableInDomainA = new TableClass();
  const tableInDomainB = new TableClass();

  test.beforeAll('Setup domains, tables, and tasks', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await domainA.create(apiContext);
      await domainB.create(apiContext);
      await tableInDomainA.create(apiContext);
      await tableInDomainB.create(apiContext);

      await apiContext.patch(
        `/api/v1/tables/${tableInDomainA.entityResponseData?.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domain',
              value: {
                id: domainA.responseData.id,
                type: 'domain',
              },
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );

      await apiContext.patch(
        `/api/v1/tables/${tableInDomainB.entityResponseData?.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domain',
              value: {
                id: domainB.responseData.id,
                type: 'domain',
              },
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );

      await apiContext.post('/api/v1/tasks', {
        data: {
          name: `Task-DomainA-${domainA.responseData.name}`,
          about: `<#E::table::${tableInDomainA.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: ['admin'],
        },
      });

      await apiContext.post('/api/v1/tasks', {
        data: {
          name: `Task-DomainB-${domainB.responseData.name}`,
          about: `<#E::table::${tableInDomainB.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: ['admin'],
        },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await tableInDomainA.delete(apiContext);
      await tableInDomainB.delete(apiContext);
      await domainA.delete(apiContext);
      await domainB.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'switching domain triggers feed API refetch on entity page',
    migratedTo.browser(
      'src/test/browser/domains/DomainPickTasks.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await loginAsIsolatedAdmin(
        browser
      );

      try {
        await tableInDomainA.visitEntityPage(page);
        await waitForAllLoadersToDisappear(page);

        const activityFeedTab = page.getByTestId('activity_feed');
        await activityFeedTab.click();
        await waitForAllLoadersToDisappear(page);

        const response = await switchDomain(
          apiContext,
          page,
          domainA.responseData
        );

        expectUnscopedTaskCount(response);
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'switching to different domain triggers new feed API call',
    migratedTo.browser(
      'src/test/browser/domains/DomainPickTasks.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await loginAsIsolatedAdmin(
        browser
      );

      try {
        await tableInDomainA.visitEntityPage(page);
        await waitForAllLoadersToDisappear(page);

        const activityFeedTab = page.getByTestId('activity_feed');
        await activityFeedTab.click();
        await waitForAllLoadersToDisappear(page);

        await switchDomain(apiContext, page, domainA.responseData);
        await waitForAllLoadersToDisappear(page);

        const response = await switchDomain(
          apiContext,
          page,
          domainB.responseData
        );

        expectUnscopedTaskCount(response);
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'selecting All Domains removes domain filter from feed API call',
    migratedTo.browser(
      'src/test/browser/domains/DomainPickTasks.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await loginAsIsolatedAdmin(
        browser
      );

      try {
        await tableInDomainA.visitEntityPage(page);
        await waitForAllLoadersToDisappear(page);

        const activityFeedTab = page.getByTestId('activity_feed');
        await activityFeedTab.click();
        await waitForAllLoadersToDisappear(page);

        await switchDomain(apiContext, page, domainA.responseData);
        await waitForAllLoadersToDisappear(page);

        const response = await switchDomain(apiContext, page);

        expectUnscopedTaskCount(response);
      } finally {
        await afterAction();
      }
    }
  );
});

test.describe('Domain Filtering - Task Counts Update', () => {
  const domain = new Domain();
  const tableInDomain = new TableClass();

  test.beforeAll('Setup domain and task', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await domain.create(apiContext);
      await tableInDomain.create(apiContext);

      await apiContext.patch(
        `/api/v1/tables/${tableInDomain.entityResponseData?.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domain',
              value: {
                id: domain.responseData.id,
                type: 'domain',
              },
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );

      await apiContext.post('/api/v1/tasks', {
        data: {
          name: `Count-Task-${domain.responseData.name}`,
          about: `<#E::table::${tableInDomain.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: ['admin'],
        },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await tableInDomain.delete(apiContext);
      await domain.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'task count API returns counts for created tasks',
    migratedTo.javaIT('TaskResourceIT#testGetCountReturnsCorrectTotals'),
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        const response = await apiContext.get('/api/v1/tasks/count');

        expect(response.ok()).toBe(true);
        const counts = await response.json();

        expect(counts).toHaveProperty('open');
        expect(counts).toHaveProperty('total');
        expect(counts.total).toBeGreaterThan(0);
      } finally {
        await afterAction();
      }
    }
  );
});

test.describe('Domain Filtering - Entity Page Activity Feed', () => {
  const domain = new Domain();
  const tableInDomain = new TableClass();

  test.beforeAll('Setup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await domain.create(apiContext);
      await tableInDomain.create(apiContext);

      await apiContext.patch(
        `/api/v1/tables/${tableInDomain.entityResponseData?.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domain',
              value: {
                id: domain.responseData.id,
                type: 'domain',
              },
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );

      await apiContext.post('/api/v1/tasks', {
        data: {
          name: `EntityPage-Task-${domain.responseData.name}`,
          about: `<#E::table::${tableInDomain.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: ['admin'],
        },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await tableInDomain.delete(apiContext);
      await domain.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'entity page activity feed refetches when domain is switched',
    migratedTo.browser(
      'src/test/browser/domains/DomainPickTasks.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await loginAsIsolatedAdmin(
        browser
      );

      try {
        await tableInDomain.visitEntityPage(page);
        await waitForAllLoadersToDisappear(page);

        const activityFeedTab = page.getByTestId('activity_feed');
        await activityFeedTab.click();
        await waitForAllLoadersToDisappear(page);

        // Switch domain and verify feeds API is called
        const response = await switchDomain(
          apiContext,
          page,
          domain.responseData
        );

        expectUnscopedTaskCount(response);
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'entity page shows task cards for entity in selected domain',
    migratedTo.browser(
      'src/test/browser/domains/DomainPickTasks.browser.test.tsx'
    ),
    async ({ page }) => {
      await tableInDomain.visitEntityPage(page);
      await waitForAllLoadersToDisappear(page);

      const activityFeedTab = page.getByTestId('activity_feed');
      await activityFeedTab.click();
      await waitForAllLoadersToDisappear(page);

      const tasksTab = page.getByTestId('activity-feed-widget-tab-Tasks');
      if (await tasksTab.isVisible()) {
        const taskListResponse = waitForTaskListResponse(page);
        await tasksTab.click();
        await taskListResponse;
        await waitForAllLoadersToDisappear(page);

        const taskCards = page.locator('[data-testid="task-feed-card"]');
        const count = await taskCards.count();

        expect(count).toBeGreaterThan(0);
      }
    }
  );
});

test.describe('Domain Filtering - API Validation', () => {
  const domain = new Domain();
  const tableInDomain = new TableClass();

  test.beforeAll('Setup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await domain.create(apiContext);
      await tableInDomain.create(apiContext);

      await apiContext.patch(
        `/api/v1/tables/${tableInDomain.entityResponseData?.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domain',
              value: {
                id: domain.responseData.id,
                type: 'domain',
              },
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );

      await apiContext.post('/api/v1/tasks', {
        data: {
          name: `API-Validation-Task-${domain.responseData.name}`,
          about: `<#E::table::${tableInDomain.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: ['admin'],
        },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    try {
      await tableInDomain.delete(apiContext);
      await domain.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'GET /tasks returns 200',
    migratedTo.javaIT('TaskResourceIT#testListTasksByStatus'),
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        const response = await apiContext.get('/api/v1/tasks');

        expect(response.ok()).toBe(true);
        const body = await response.json();
        expect(body.data).toBeDefined();
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'GET /tasks/count returns task counts',
    migratedTo.javaIT('TaskResourceIT#testGetCountReturnsCorrectTotals'),
    async ({ browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);

      try {
        const response = await apiContext.get('/api/v1/tasks/count');

        expect(response.ok()).toBe(true);
        const counts = await response.json();

        expect(counts).toHaveProperty('open');
        expect(counts).toHaveProperty('total');
        expect(counts.total).toBeGreaterThan(0);
      } finally {
        await afterAction();
      }
    }
  );
});
