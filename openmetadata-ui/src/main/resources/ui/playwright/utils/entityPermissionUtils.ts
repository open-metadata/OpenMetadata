/*
 *  Copyright 2024 Collate.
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

import { Browser, expect, Page } from '@playwright/test';
import { ContainerClass } from '../support/entity/ContainerClass';
import { DashboardClass } from '../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../support/entity/DashboardDataModelClass';
import { DatabaseClass } from '../support/entity/DatabaseClass';
import { DirectoryClass } from '../support/entity/DirectoryClass';
import { EntityClass } from '../support/entity/EntityClass';
import { FileClass } from '../support/entity/FileClass';
import { MetricClass } from '../support/entity/MetricClass';
import { MlModelClass } from '../support/entity/MlModelClass';
import { PipelineClass } from '../support/entity/PipelineClass';
import { SearchIndexClass } from '../support/entity/SearchIndexClass';
import { DashboardServiceClass } from '../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../support/entity/service/DatabaseServiceClass';
import { SpreadsheetClass } from '../support/entity/SpreadsheetClass';
import { TableClass } from '../support/entity/TableClass';
import { TopicClass } from '../support/entity/TopicClass';
import { WorksheetClass } from '../support/entity/WorksheetClass';
import { UserClass } from '../support/user/UserClass';
import { clickOutside, redirectToHomePage } from './common';
import {
  addCustomPropertiesForEntity,
  getCustomPropertyEditButton,
} from './customProperty';
import { expandHeaderProperties, waitForAllLoadersToDisappear } from './entity';
import { settingClick, SettingOptionsType } from './sidebar';

// All operations across all entities
export const ALL_OPERATIONS = [
  // Common operations
  'EditDescription',
  'EditOwners',
  'EditTier',
  'EditDisplayName',
  'EditTags',
  'EditGlossaryTerms',
  'EditCustomFields',
  'Delete',

  // Entity specific operations
  'ViewQueries',
  'ViewSampleData',
  'ViewDataProfile',
  'ViewTests',
  'ViewUsage',
  'EditQueries',
  'EditDataProfile',
  'EditSampleData',
  'EditTests',
  'EditStatus',
  'EditLineage',
];

// Helper function to check element visibility based on configuration
const checkElementVisibility = async (
  testUserPage: Page,
  config: {
    testId: string;
    type: string;
    containers?: string[];
  },
  effect: 'allow' | 'deny'
) => {
  const { testId, type } = config;

  if (effect === 'allow') {
    switch (type) {
      case 'direct': {
        await expect(
          testUserPage
            .locator(`[data-testid="${testId}"]`)
            .filter({ visible: true })
        ).not.toHaveCount(0);

        break;
      }

      case 'multiple-containers': {
        // Handle elements that exist in multiple containers. A container
        // testId (e.g. tags-container) can be rendered once per row/column
        // (e.g. Container entities' data model table), so resolve each
        // locator to its full list of matched buttons via `.all()` instead
        // of calling `.isVisible()` directly on a locator that may match
        // more than one element (which throws a strict-mode violation).
        const containerLocators =
          config.containers?.map((container) =>
            testUserPage
              .locator(`[data-testid="${container}"]`)
              .locator(`button[data-testid="${testId}"]`)
          ) || [];

        // `.all()` resolves against whatever is in the DOM at that instant --
        // unlike `expect(locator)`, it does not auto-wait. The containers and
        // their buttons mount asynchronously, so on a loaded CI runner the list
        // came back empty and `.some()` failed outright rather than waiting
        // (chromium-14, "Topic allow common operations permissions"). Retry the
        // whole read so the assertion measures the settled page.
        await expect(async () => {
          const containerButtons = await Promise.all(
            containerLocators.map((locator) => locator.all())
          );

          const containerVisibilityChecks = await Promise.all(
            containerButtons.flat().map((button) => button.isVisible())
          );

          // In allow case: any one of the matched buttons should be visible
          expect(
            containerVisibilityChecks.some((visible) => visible)
          ).toBeTruthy();
        }).toPass({ timeout: 15_000 });

        break;
      }

      case 'with-manage-button': {
        const manageButton = testUserPage.locator(
          '[data-testid="manage-button"]'
        );
        if (await manageButton.isVisible()) {
          await manageButton.click();

          await expect(
            testUserPage.locator(`[data-testid="${testId}"]`)
          ).toBeVisible();

          // The core menu is modal: while open, its underlay swallows the next
          // manage-button click, so close it before the following check.
          await clickOutside(testUserPage);
          await expect(
            testUserPage.getByTestId('manage-dropdown-list-container')
          ).not.toBeVisible();
        }

        break;
      }
      case 'label': {
        // A label string can legitimately appear more than once on the page, so
        // assert that at least one visible match exists.
        await expect(
          testUserPage.getByText(testId).filter({ visible: true })
        ).not.toHaveCount(0);

        break;
      }

      default: {
        await expect(
          testUserPage.locator(`[data-testid="${testId}"]`)
        ).toBeVisible();
      }
    }
  } else {
    // Deny effect
    switch (type) {
      case 'direct': {
        await expect(
          testUserPage.locator(`[data-testid="${testId}"]`).first()
        ).not.toBeVisible();

        break;
      }

      case 'multiple-containers': {
        const containers = config.containers ?? [];
        const containerSelector = containers
          .map((container) => `[data-testid="${container}"]`)
          .join(', ');
        const buttonSelector = containers
          .map(
            (container) =>
              `[data-testid="${container}"] button[data-testid="${testId}"]`
          )
          .join(', ');

        // An empty list is not evidence of denial. The previous check read
        // `.all()` and asserted `.every(v => !v)`, which is vacuously true when
        // nothing has mounted -- and that is exactly what happened: measured
        // across fourteen entity types, the button list resolved to zero
        // elements every single time, so the assertion never once separated a
        // denied page from an unrendered one.
        //
        // Anchor on the containers instead. They render regardless of
        // permission (GlossaryTermsSection emits glossary-container in both its
        // branches); only the button inside is gated, since TagsContainerV2
        // renders add-tag behind `permission && isEmpty(tags)`. So the button is
        // absent from the DOM rather than merely hidden, and asserting its
        // absence only means something once its container is on the page.
        await expect(testUserPage.locator(containerSelector)).not.toHaveCount(
          0
        );
        await expect(testUserPage.locator(buttonSelector)).toHaveCount(0);

        break;
      }

      case 'with-manage-button': {
        const manageButton = testUserPage.locator(
          '[data-testid="manage-button"]'
        );
        if (await manageButton.isVisible()) {
          await manageButton.click();

          await expect(
            testUserPage.locator(`[data-testid="${testId}"]`)
          ).not.toBeVisible();

          // The core menu is modal: while open, its underlay swallows the next
          // manage-button click, so close it before the following check.
          await clickOutside(testUserPage);
          await expect(
            testUserPage.getByTestId('manage-dropdown-list-container')
          ).not.toBeVisible();
        }

        break;
      }
      case 'label': {
        await expect(
          testUserPage.getByText(testId).filter({ visible: true })
        ).toHaveCount(0);

        break;
      }

      default: {
        await expect(
          testUserPage.locator(`[data-testid="${testId}"]`)
        ).not.toBeVisible();
      }
    }
  }
};

// Test common operations for any entity
export const testCommonOperations = async (
  testUserPage: Page,
  entity: EntityClass,
  effect: 'allow' | 'deny'
) => {
  // Navigate to entity page
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Define test configurations with special handling
  const testIdsConfigs = [
    { testId: 'edit-description', type: 'direct' },
    {
      testId: 'add-tag',
      type: 'multiple-containers',
      containers: ['tags-container', 'glossary-container'],
    },
    { testId: 'edit-tier', type: 'direct' },
    { testId: 'edit-owner', type: 'direct' },
    { testId: 'rename-button', type: 'with-manage-button' },
    { testId: 'delete-button', type: 'with-manage-button' },
  ];

  await expect(
    testUserPage.locator('[data-testid="entity-header-title"]')
  ).toBeVisible();

  for (const config of testIdsConfigs) {
    await checkElementVisibility(testUserPage, config, effect);
  }

  if (effect === 'deny') {
    const tierLocator = testUserPage.getByTestId('Tier');
    if (await tierLocator.isVisible()) {
      await tierLocator.click();
      await expect(
        testUserPage.getByTestId('drop-down-menu')
      ).not.toBeVisible();
    }

    const certLocator = testUserPage.getByTestId('certification-value');
    if (await certLocator.isVisible()) {
      await certLocator.click();
      await expect(
        testUserPage.getByTestId('drop-down-menu')
      ).not.toBeVisible();
    }
  }

  // Check custom properties
  const customPropertiesLocator = testUserPage.getByTestId('custom_properties');
  if (await customPropertiesLocator.isVisible()) {
    await customPropertiesLocator.click();
    const visibleEditButtons = getCustomPropertyEditButton(
      testUserPage.getByTestId('custom-properties-card')
    ).filter({ visible: true });
    if (effect === 'allow') {
      await expect(visibleEditButtons).not.toHaveCount(0);
    } else {
      await expect(visibleEditButtons).toHaveCount(0);
    }
  }
};

// Helper function to test permission error visibility
export const testPermissionErrorVisibility = async (
  testUserPage: Page,
  testId: string,
  effect: 'allow' | 'deny',
  expectedErrorMessage?: string
) => {
  await testUserPage.locator(`[data-testid="${testId}"]`).click();

  if (effect === 'deny') {
    await expect(
      testUserPage
        .locator('[data-testid="permission-error-placeholder"]')
        .getByText(
          expectedErrorMessage || "You don't have necessary permissions."
        )
    ).toBeVisible();
  } else {
    await expect(
      testUserPage
        .locator('[data-testid="permission-error-placeholder"]')
        .getByText(
          expectedErrorMessage || "You don't have necessary permissions."
        )
    ).not.toBeVisible();
  }
};

// Helper function to test profiler tab permissions
export const testProfilerTabPermission = async (
  testUserPage: Page,
  tabName: string,
  effect: 'allow' | 'deny',
  expectedErrorMessage?: string
) => {
  await testUserPage.getByRole('tab', { name: tabName }).click();

  if (effect === 'deny') {
    await expect(
      testUserPage
        .locator('[data-testid="permission-error-placeholder"]')
        .getByText(
          expectedErrorMessage || "You don't have necessary permissions."
        )
    ).toBeVisible();
  } else {
    await expect(
      testUserPage.locator('[data-testid="permission-error-placeholder"]')
    ).not.toBeVisible();
  }
};

// Entity-specific test functions
/**
 * Usage sits past the header's first five properties on these pages, so it is
 * behind Show more; without ViewUsage the header has no Usage property at all.
 */
const checkHeaderUsage = async (
  testUserPage: Page,
  effect: 'allow' | 'deny',
  { isHeaderCollapsed = true }: { isHeaderCollapsed?: boolean } = {}
) => {
  await expect(
    testUserPage.getByTestId('data-asset-header-metadata')
  ).toBeVisible();

  if (isHeaderCollapsed) {
    await expandHeaderProperties(testUserPage);
  } else {
    await expect(
      testUserPage.getByTestId('header-properties-toggle')
    ).toHaveCount(0);
  }

  const usage = testUserPage
    .getByTestId('data-asset-header-metadata')
    .getByTestId('header-property-usage');

  if (effect === 'allow') {
    await expect(usage).toBeVisible();
  } else {
    await expect(usage).not.toBeAttached();
  }
};

export const testTableSpecificOperations = async (
  testUserPage: Page,
  entity: TableClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test ViewQueries
  await testPermissionErrorVisibility(
    testUserPage,
    'table_queries',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Queries permission."
  );

  // Test ViewSampleData
  await testPermissionErrorVisibility(
    testUserPage,
    'sample_data',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Sample Data permission."
  );

  // Test ViewDataProfile
  await testUserPage.locator('[data-testid="profiler"]').click();

  // Test Table Profile
  await testProfilerTabPermission(
    testUserPage,
    'Table Profile',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Data Observability permission."
  );

  // Test Column Profile
  await testProfilerTabPermission(
    testUserPage,
    'Column Profile',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the ViewDataProfile permission."
  );

  // Test Data Quality
  await testProfilerTabPermission(
    testUserPage,
    'Data Quality',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Data Observability permission."
  );

  // Without Usage the table header fits in six properties, so nothing is collapsed.
  await checkHeaderUsage(testUserPage, effect, {
    isHeaderCollapsed: effect === 'allow',
  });
};

export const testTopicSpecificOperations = async (
  testUserPage: Page,
  entity: TopicClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test ViewSampleData for Topic
  await testPermissionErrorVisibility(
    testUserPage,
    'sample_data',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Sample Data permission."
  );
};

export const testPipelineSpecificOperations = async (
  testUserPage: Page,
  entity: PipelineClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test Edit Lineage for Pipeline
  await testUserPage.getByRole('tab', { name: 'Lineage' }).click();
  await waitForAllLoadersToDisappear(testUserPage);

  if (effect === 'allow') {
    await expect(testUserPage.getByTestId('lineage-node-menu')).not.toHaveCount(
      0
    );
  } else {
    await expect(testUserPage.locator('.react-flow__node')).not.toHaveCount(0);
    await expect(testUserPage.getByTestId('lineage-node-menu')).toHaveCount(0);
  }
};

export const testSearchIndexSpecificOperations = async (
  testUserPage: Page,
  entity: SearchIndexClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test ViewUsage for Search Index
  await testPermissionErrorVisibility(
    testUserPage,
    'sample_data',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Sample Data permission."
  );
};

export const testStoredProcedureSpecificOperations = async (
  testUserPage: Page,
  entity: TableClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test ViewUsage for Stored Procedure
  await testPermissionErrorVisibility(
    testUserPage,
    'usage',
    effect,
    "You don't have necessary permissions. Please check with the admin to get the View Usage permission."
  );
};

export const testDatabaseSpecificOperations = async (
  testUserPage: Page,
  entity: DatabaseClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  await expect(
    testUserPage.getByTestId('database-databaseSchemas')
  ).toBeVisible();

  await waitForAllLoadersToDisappear(testUserPage);

  await checkElementVisibility(
    testUserPage,
    { testId: 'Usage', type: 'label' },
    effect
  );
};

export const testDashboardDataModelSpecificOperations = async (
  testUserPage: Page,
  entity: DashboardDataModelClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Test Edit Lineage for Dashboard Data Model
  await testUserPage.getByRole('tab', { name: 'Lineage' }).click();
  await waitForAllLoadersToDisappear(testUserPage);

  if (effect === 'allow') {
    await expect(testUserPage.getByTestId('lineage-node-menu')).not.toHaveCount(
      0
    );
  } else {
    await expect(testUserPage.locator('.react-flow__node')).not.toHaveCount(0);
    await expect(testUserPage.getByTestId('lineage-node-menu')).toHaveCount(0);
  }
};

// Regression test for updateVote dropping usageSummary from the re-fetch.
// Only called for the 'allow' effect: verifies Usage label is still visible
// after a vote action triggers the re-fetch of entity details.
const testVotePreservesUsage = async (testUserPage: Page) => {
  await testUserPage.locator('[data-testid="up-vote-btn"]').click();
  await expect(
    testUserPage
      .getByTestId('data-asset-header-metadata')
      .getByTestId('header-property-usage')
  ).toBeVisible();
};

export const testDashboardSpecificOperations = async (
  testUserPage: Page,
  entity: DashboardClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // Without Usage the dashboard header fits in six properties, so nothing is collapsed.
  await checkHeaderUsage(testUserPage, effect, {
    isHeaderCollapsed: effect === 'allow',
  });

  if (effect === 'allow') {
    await testVotePreservesUsage(testUserPage);
  }
};

export const testMlModelSpecificOperations = async (
  testUserPage: Page,
  entity: MlModelClass,
  effect: 'allow' | 'deny'
) => {
  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  // The ML model header fits in six properties with or without Usage.
  await checkHeaderUsage(testUserPage, effect, { isHeaderCollapsed: false });

  if (effect === 'allow') {
    await testVotePreservesUsage(testUserPage);
  }
};

// Helper function to run common permission tests
export const runCommonPermissionTests = async (
  testUserPage: Page,
  entity: EntityClass,
  effect: 'allow' | 'deny'
) => {
  await testCommonOperations(testUserPage, entity, effect);
};

export const runEntitySpecificPermissionTests = async (
  testUserPage: Page,
  entity: EntityClass,
  effect: 'allow' | 'deny',
  specificTest: (
    page: Page,
    entity: EntityClass,
    effect: 'allow' | 'deny'
  ) => Promise<void>
) => {
  await specificTest(testUserPage, entity, effect);
};

// Entity configuration with their specific test functions
export const entityConfig = {
  Table: {
    class: TableClass,
    specificTest: testTableSpecificOperations,
  },
  Dashboard: {
    class: DashboardClass,
    specificTest: testDashboardSpecificOperations,
  },
  Pipeline: {
    class: PipelineClass,
    specificTest: testPipelineSpecificOperations,
  },
  Topic: {
    class: TopicClass,
    specificTest: testTopicSpecificOperations,
  },
  MlModel: {
    class: MlModelClass,
    specificTest: testMlModelSpecificOperations,
  },
  Container: {
    class: ContainerClass,
  },
  SearchIndex: {
    class: SearchIndexClass,
    specificTest: testSearchIndexSpecificOperations,
  },
  DashboardDataModel: {
    class: DashboardDataModelClass,
    specificTest: testDashboardDataModelSpecificOperations,
  },
  Metric: {
    class: MetricClass,
  },
  Directory: {
    class: DirectoryClass,
  },
  File: {
    class: FileClass,
  },
  Spreadsheet: {
    class: SpreadsheetClass,
  },
  Worksheet: {
    class: WorksheetClass,
  },
  Database: {
    class: DatabaseClass,
    specificTest: testDatabaseSpecificOperations,
  },
} as const;

export const testDatabaseServiceSpecificOperations = async (
  testUserPage: Page,
  entity: DatabaseServiceClass,
  _effect: 'allow' | 'deny'
) => {
  const databasesResponsePromise = testUserPage.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/databases') &&
      response.request().method() === 'GET'
  );

  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  const databasesResponse = await databasesResponsePromise;

  expect(databasesResponse.status()).toBe(200);

  await expect(
    testUserPage.locator('[data-testid="service-children-table"]')
  ).toBeVisible();
};

export const testDashboardServiceSpecificOperations = async (
  testUserPage: Page,
  entity: DashboardServiceClass,
  _effect: 'allow' | 'deny'
) => {
  const dashboardsResponsePromise = testUserPage.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/dashboards') &&
      response.request().method() === 'GET'
  );

  await redirectToHomePage(testUserPage);
  await entity.visitEntityPage(testUserPage);

  const dashboardsResponse = await dashboardsResponsePromise;

  expect(dashboardsResponse.status()).toBe(200);

  await expect(
    testUserPage.locator('[data-testid="service-children-table"]')
  ).toBeVisible();
};

export const serviceEntityConfig = {
  'Database Service': {
    class: DatabaseServiceClass,
    specificTest: testDatabaseServiceSpecificOperations,
  },
  'Dashboard Service': {
    class: DashboardServiceClass,
    specificTest: testDashboardServiceSpecificOperations,
  },
} as const;

// Function to create custom properties for different entity types
export const createCustomPropertyForEntity = async (
  browser: Browser,
  entityType: string,
  customPropertyName: string,
  adminUser: UserClass
) => {
  const page = await browser.newPage();
  await adminUser.signIn(page);

  // Map entity types to their correct API types (same as used in working tests)
  const entityTypeMapping: Record<string, string> = {
    Table: 'tables',
    Dashboard: 'dashboards',
    Pipeline: 'pipelines',
    Topic: 'topics',
    MlModel: 'mlmodels',
    Container: 'containers',
    SearchIndex: 'searchIndexes',
    DashboardDataModel: 'dashboardDataModels',
    Metric: 'metrics',
    Database: 'databases',
    DatabaseSchema: 'databaseSchemas',
    'Database Schema': 'databaseSchemas',
    StoredProcedure: 'storedProcedures',
    GlossaryTerm: 'glossaryTerm',
    Domain: 'domains',
    ApiCollection: 'apiCollections',
    ApiEndpoint: 'apiEndpoints',
    DataProduct: 'dataProducts',
    Directory: 'directories',
    File: 'files',
    Spreadsheet: 'spreadsheets',
    Worksheet: 'worksheets',
  };

  const entityApiType =
    entityTypeMapping[entityType] || entityType.toLowerCase();

  await settingClick(page, entityApiType as SettingOptionsType, true);

  await addCustomPropertiesForEntity({
    page,
    propertyName: customPropertyName,
    customPropertyData: {
      description: `Test ${entityType} custom property`,
      entityApiType,
    },
    customType: 'String',
  });

  await page.close();
};
