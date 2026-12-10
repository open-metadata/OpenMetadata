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
import { expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { ApiCollectionClass } from '../../support/entity/ApiCollectionClass';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DatabaseClass } from '../../support/entity/DatabaseClass';
import { DatabaseSchemaClass } from '../../support/entity/DatabaseSchemaClass';
import { DirectoryClass } from '../../support/entity/DirectoryClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { FileClass } from '../../support/entity/FileClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { ApiServiceClass } from '../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { DriveServiceClass } from '../../support/entity/service/DriveServiceClass';
import { MessagingServiceClass } from '../../support/entity/service/MessagingServiceClass';
import { MlmodelServiceClass } from '../../support/entity/service/MlmodelServiceClass';
import { PipelineServiceClass } from '../../support/entity/service/PipelineServiceClass';
import { SearchIndexServiceClass } from '../../support/entity/service/SearchIndexServiceClass';
import { StorageServiceClass } from '../../support/entity/service/StorageServiceClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { WorksheetClass } from '../../support/entity/WorksheetClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { authenticateAdminPage, performAdminLogin } from '../../utils/admin';
import {
  assignDataProduct,
  clickOutside,
  searchDataProductOptions,
  toastNotification,
} from '../../utils/common';
import { DATA_ASSET_RULES } from '../../utils/dataAssetRules';
import { getDomainNode, setDomain } from '../../utils/domainPicker';
import {
  addOwner,
  assignGlossaryTerm,
  updateDescription,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { test } from '../fixtures/pages';

const entities = [
  ApiEndpointClass,
  TableClass,
  StoredProcedureClass,
  DashboardClass,
  PipelineClass,
  TopicClass,
  MlModelClass,
  ContainerClass,
  SearchIndexClass,
  DashboardDataModelClass,
  MetricClass,
  ChartClass,
  DirectoryClass,
  FileClass,
  SpreadsheetClass,
  WorksheetClass,
  ApiServiceClass,
  ApiCollectionClass,
  DatabaseServiceClass,
  DashboardServiceClass,
  MessagingServiceClass,
  MlmodelServiceClass,
  PipelineServiceClass,
  SearchIndexServiceClass,
  StorageServiceClass,
  DatabaseClass,
  DatabaseSchemaClass,
  DriveServiceClass,
] as const;

// The specs' types split across two browser test files: data assets, and
// services with the database, schema and API collection pages under them.
const SERVICE_LEVEL_TYPES = ['Database', 'Database Schema', 'Api Collection'];
const rulesBrowserTest = (entityName: string) =>
  `src/test/browser/data-asset-rules/DataAssetRulesOn.${
    entityName.includes('Service') || SERVICE_LEVEL_TYPES.includes(entityName)
      ? 'Services'
      : 'DataAssets'
  }.browser.test.tsx`;

const user = new UserClass();
const user2 = new UserClass();
const team = new TeamClass();
const table = new TableClass();
const table2 = new TableClass();
const table3 = new TableClass();
const domain = new Domain();
const domain2 = new Domain();
const testDataProducts = [new DataProduct([domain]), new DataProduct([domain])];
const createdDataProducts: DataProduct[] = [];
const glossary = new Glossary();
const glossaryTerm = new GlossaryTerm(glossary);
const glossaryTerm2 = new GlossaryTerm(glossary);

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  createdDataProducts.length = 0;
  test.setTimeout(test.info().timeout * 3);

  const { apiContext, afterAction } = await performAdminLogin(browser);
  await user.create(apiContext);
  await user2.create(apiContext);
  await team.create(apiContext);
  await table.create(apiContext);
  await table2.create(apiContext);
  await table3.create(apiContext);
  await domain.create(apiContext);
  await domain2.create(apiContext);
  for (const dp of testDataProducts) {
    await dp.create(apiContext);
    createdDataProducts.push(dp);
  }
  await glossary.create(apiContext);
  await glossaryTerm.create(apiContext);
  await glossaryTerm2.create(apiContext);

  // Enable All the Data Asset Rules
  await apiContext.put(`/api/v1/system/settings`, {
    data: {
      config_type: 'entityRulesSettings',
      config_value: {
        entitySemantics: DATA_ASSET_RULES,
      },
    },
    headers: {
      'Content-Type': 'application/json',
    },
  });

  await afterAction();
});

test.describe(
  `Data Asset Rules Enabled`,
  {
    tag: '@dataAssetRules',
  },
  async () => {
    for (const EntityClass of entities) {
      const entity = new EntityClass();
      const entityName = entity.getType();

      test(
        `Verify the ${entityName} Entity Action items after rules is Enabled`,
        migratedTo.split(
          rulesBrowserTest(entityName),
          'DataAssetRulesIT#rulesOn_acceptOneValueAndRejectASecond'
        ),
        async ({ page, browser }) => {
          test.slow(true);

          const { apiContext, afterAction } = await performAdminLogin(browser);
          await entity.create(apiContext);
          await afterAction();

          await authenticateAdminPage(page);
          await entity.visitEntityPage(page);

          // If after adding single team it closes then default rule is working. Single team or multiple users
          await addOwner({
            page,
            owner: team.responseData.displayName,
            type: 'Teams',
            endpoint: entity.endpoint,
            dataTestId: 'data-assets-header',
          });

          // Single Domain Add Check
          await setDomain(page, domain.responseData);

          // Exclude this check at Service Level Entities
          if (!entityName.includes('Service')) {
            // Here the createdDataProducts[1] will only be available due to single select type is enabled
            await assignDataProduct(page, domain.responseData, [
              createdDataProducts[0].responseData,
            ]);
            await assignDataProduct(
              page,
              domain.responseData,
              [createdDataProducts[1].responseData],
              'Edit'
            );

            await expect(
              page
                .getByTestId('KnowledgePanel.DataProducts')
                .getByTestId('data-products-list')
                .getByTestId(
                  `data-product-${createdDataProducts[0].responseData.fullyQualifiedName}`
                )
            ).not.toBeVisible();
          }

          if (entityName === 'Table') {
            // Only glossaryTerm2.responseData data will be available due to single select type is enabled
            await assignGlossaryTerm(
              page,
              glossaryTerm.responseData,
              'Add',
              entity.endpoint
            );
            await assignGlossaryTerm(
              page,
              glossaryTerm2.responseData,
              'Edit',
              entity.endpoint
            );

            await expect(
              page
                .getByTestId('KnowledgePanel.GlossaryTerms')
                .getByTestId('glossary-container')
                .getByTestId(
                  `tag-${glossaryTerm.responseData.fullyQualifiedName}`
                )
            ).not.toBeVisible();
          }
        }
      );
    }
  }
);

test.describe(
  `GlossaryTerm Domain Entity Rules Enabled`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    // Verify entity rules restrict to single domain selection for glossary term
    test(
      'should enforce single domain selection for glossary term when entity rules are enabled',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#rulesOn_acceptOneValueAndRejectASecond'
      ),
      async ({ page, browser }) => {
        test.slow(true);
        const { apiContext, afterAction } = await performAdminLogin(browser);
        const testDomain1 = new Domain();
        const testDomain2 = new Domain();
        const testGlossary = new Glossary();
        const testGlossaryTerm = new GlossaryTerm(testGlossary);

        try {
          await testDomain1.create(apiContext);
          await testDomain2.create(apiContext);
          await testGlossary.create(apiContext);
          await testGlossaryTerm.create(apiContext);

          // Navigate to glossary term page with full page load
          await page.goto(
            `/glossary/${encodeURIComponent(
              testGlossaryTerm.responseData.fullyQualifiedName
            )}`,
            { waitUntil: 'domcontentloaded' }
          );

          await page.waitForLoadState('domcontentloaded');
          await waitForAllLoadersToDisappear(page);

          // Open domain selector to verify single-select mode (no checkboxes)
          await page.getByTestId('add-domain').click();
          await waitForAllLoadersToDisappear(page);

          // Verify checkboxes are NOT present (single-select mode)
          await expect(
            page
              .getByTestId('domain-selectable-tree-popover')
              .locator('[data-testid^="checkbox-"]')
          ).toHaveCount(0);

          // Close the selector by clicking outside
          await clickOutside(page);

          // Wait for domain selector to be fully closed
          await page.getByTestId('domain-selectable-tree-search').waitFor({
            state: 'detached',
          });

          // Assign first domain (single-select mode)
          await setDomain(page, testDomain1.responseData);

          // Verify first domain is visible
          await expect(
            page.getByTestId(
              `domain-tag-${testDomain1.responseData.fullyQualifiedName}`
            )
          ).toBeVisible();

          // Assign second domain (should REPLACE first, not add to it)
          await setDomain(page, testDomain2.responseData, {
            trigger: 'edit-domain',
          });

          // Verify second domain is visible
          await expect(
            page.getByTestId(
              `domain-tag-${testDomain2.responseData.fullyQualifiedName}`
            )
          ).toBeVisible();

          // Verify first domain is NOT visible (replaced, not added)
          // This confirms single-select mode is enforced by entity rules
          await expect(
            page.getByTestId(
              `domain-tag-${testDomain1.responseData.fullyQualifiedName}`
            )
          ).not.toBeVisible();

          // Single domain assigned, so no overflow button.
          await expect(page.getByTestId('show-all-domains')).not.toBeVisible();
        } finally {
          await testGlossaryTerm.delete(apiContext);
          await testGlossary.delete(apiContext);
          await testDomain1.delete(apiContext);
          await testDomain2.delete(apiContext);
          await afterAction();
        }
      }
    );
  }
);

test.describe(
  `Data Product Domain Validation Rule Enabled`,
  {
    tag: '@dataAssetRules',
  },
  () => {
    const assetDomain = new Domain();
    const productDomain = new Domain();
    const sameDomainDataProduct = new DataProduct([assetDomain]);
    const otherDomainDataProduct = new DataProduct([productDomain]);
    const crossTable = new TableClass();
    // Fixtures for the "Add Assets" picker test: a Data Product in
    // productDomain, an asset in the same domain (must be offered) and an asset
    // in a different domain (must be scoped out).
    const pickerDataProduct = new DataProduct([productDomain]);
    const sameDomainTable = new TableClass();
    const otherDomainTable = new TableClass();
    // In assetDomain with a Data Product from assetDomain, so moving it to
    // productDomain is rejected by the rule.
    const rejectedDomainTable = new TableClass();
    // Domain comes only from its schema; carries a Data Product of that domain.
    // Owns its service so patching the schema's domain leaves shared fixtures alone.
    const inheritedDomainTable = new TableClass({
      service: new DatabaseServiceClass(),
    });

    test.beforeAll('Setup cross-domain data', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await assetDomain.create(apiContext);
      await productDomain.create(apiContext);
      await sameDomainDataProduct.create(apiContext);
      await otherDomainDataProduct.create(apiContext);
      await crossTable.create(apiContext);
      await pickerDataProduct.create(apiContext);
      await sameDomainTable.create(apiContext);
      await otherDomainTable.create(apiContext);
      await sameDomainTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: productDomain.responseData.id, type: 'domain' }],
          },
        ],
      });
      await otherDomainTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: assetDomain.responseData.id, type: 'domain' }],
          },
        ],
      });
      await rejectedDomainTable.create(apiContext);
      await rejectedDomainTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: assetDomain.responseData.id, type: 'domain' }],
          },
          {
            op: 'add',
            path: '/dataProducts',
            value: [
              {
                id: sameDomainDataProduct.responseData.id,
                type: 'dataProduct',
              },
            ],
          },
        ],
      });
      await inheritedDomainTable.create(apiContext);
      await apiContext.patch(
        `/api/v1/databaseSchemas/${inheritedDomainTable.schemaResponseData.id}`,
        {
          data: [
            {
              op: 'add',
              path: '/domains',
              value: [{ id: assetDomain.responseData.id, type: 'domain' }],
            },
          ],
          headers: { 'Content-Type': 'application/json-patch+json' },
        }
      );
      await inheritedDomainTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/dataProducts',
            value: [
              {
                id: sameDomainDataProduct.responseData.id,
                type: 'dataProduct',
              },
            ],
          },
        ],
      });
      await afterAction();
    });

    test.afterAll('Cleanup cross-domain data', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await inheritedDomainTable.delete(apiContext);
      await rejectedDomainTable.delete(apiContext);
      await otherDomainTable.delete(apiContext);
      await sameDomainTable.delete(apiContext);
      await pickerDataProduct.delete(apiContext);
      await crossTable.delete(apiContext);
      await sameDomainDataProduct.delete(apiContext);
      await otherDomainDataProduct.delete(apiContext);
      await productDomain.delete(apiContext);
      await assetDomain.delete(apiContext);
      await afterAction();
    });

    // With the "Data Product Domain Validation" rule enabled, the Data Product
    // dropdown stays scoped to the asset's domain, so a Data Product from a
    // different domain is not offered.
    test(
      'should not list Data Products from a different domain',
      migratedTo.browser(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx'
      ),
      async ({ page }) => {
        await authenticateAdminPage(page);
        await crossTable.visitEntityPage(page);

        await setDomain(page, assetDomain.responseData);

        await page
          .getByTestId('KnowledgePanel.DataProducts')
          .getByTestId('data-products-container')
          .getByTestId('add-data-product')
          .click();

        const sameDomainFqn =
          sameDomainDataProduct.responseData.fullyQualifiedName;
        const otherDomainFqn =
          otherDomainDataProduct.responseData.fullyQualifiedName;

        const sameDomainOption = await searchDataProductOptions(page, {
          displayName: sameDomainDataProduct.data.displayName,
          fullyQualifiedName: sameDomainFqn,
        });
        await expect(sameDomainOption).toBeVisible();

        // Scoped to the asset's domain, so a Data Product from another domain is
        // not offered.
        const otherDomainOption = await searchDataProductOptions(page, {
          displayName: otherDomainDataProduct.data.displayName,
          fullyQualifiedName: otherDomainFqn,
        });
        await expect(otherDomainOption).toBeHidden();
      }
    );

    // The table's domain is inherited from its schema, so the rule must count
    // it instead of treating the table as domain-less and rejecting every edit.
    test(
      'should allow updates to an asset with an inherited domain and a Data Product',
      migratedTo.javaIT(
        'DataProductResourceIT#test_updatesToAssetWithInheritedDomainAndDataProductPassDomainValidation'
      ),
      async ({ page }) => {
        await authenticateAdminPage(page);
        await inheritedDomainTable.visitEntityPage(page);

        const description = `edited with inherited domain ${Date.now()}`;
        await updateDescription(
          page,
          description,
          false,
          undefined,
          EntityTypeEndpoint.Table
        );

        await expect(
          page.getByTestId('asset-description-container').getByText(description)
        ).toBeVisible();
        await expect(
          page
            .getByTestId('KnowledgePanel.DataProducts')
            .getByTestId(
              `data-product-${sameDomainDataProduct.responseData.fullyQualifiedName}`
            )
        ).toBeVisible();
      }
    );

    // A rejected domain change must not leave the picker on the rejected
    // domain: the header keeps the saved one, and so must the reopened picker.
    test(
      'should keep the saved domain selected after the rule rejects a domain change',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#rulesOn_rejectMovingAnAssetAwayFromItsDataProductsDomain'
      ),
      async ({ page }) => {
        await authenticateAdminPage(page);
        await rejectedDomainTable.visitEntityPage(page);

        const patchResponse = await setDomain(
          page,
          productDomain.responseData,
          {
            verify: 'none',
          }
        );

        expect(patchResponse?.status()).toBe(400);

        await toastNotification(page, /Data Product Domain Validation/);
        await expect(
          page.getByTestId(
            `domain-tag-${assetDomain.responseData.fullyQualifiedName}`
          )
        ).toBeVisible();

        await page.getByTestId('add-domain').click();
        const searchBox = page.getByTestId('domain-selectable-tree-search');
        await expect(searchBox).toBeVisible();

        // Searched one at a time: the unsearched root listing is capped, so a
        // busy CI catalog may not have either test domain on it.
        for (const [target, selected] of [
          [assetDomain, 'true'],
          [productDomain, 'false'],
        ] as const) {
          const node = getDomainNode(page, target.responseData);
          await expect(async () => {
            await searchBox.fill('');
            await searchBox.fill(target.responseData.name);
            await expect(node).toBeVisible({ timeout: 5_000 });
          }).toPass({ timeout: 90_000 });

          await expect(node).toHaveAttribute('data-selected', selected);
        }
      }
    );

    // With the rule enabled, the "Add Assets" picker on a Data Product stays
    // scoped to the Data Product's own domain, so an asset from a different
    // domain is not offered (#32297).
    test(
      'should scope the Add Assets picker to the Data Product domain',
      migratedTo.split(
        'src/test/browser/data-asset-rules/DataAssetRulesDomains.browser.test.tsx',
        'DataAssetRulesIT#domainRule_decidesWhetherADataProductTakesAnAssetFromAnotherDomain'
      ),
      async ({ page }) => {
        await authenticateAdminPage(page);
        await pickerDataProduct.visitEntityPage(page);

        const initialSearch = page.waitForResponse(
          '/api/v1/search/query?q=&index=all&*'
        );
        await page.getByTestId('data-product-details-add-button').click();
        await initialSearch;

        const drawer = page.getByTestId('asset-selection-modal');
        await drawer.waitFor({ state: 'visible' });

        const sameDomainName = sameDomainTable.entityResponseData.name;
        const sameDomainFqn =
          sameDomainTable.entityResponseData.fullyQualifiedName;
        const otherDomainName = otherDomainTable.entityResponseData.name;
        const otherDomainFqn =
          otherDomainTable.entityResponseData.fullyQualifiedName;

        // Positive control: an asset in the Data Product's domain is offered.
        const sameDomainSearch = page.waitForResponse(
          `/api/v1/search/query?q=${encodeURIComponent(
            sameDomainName
          )}&index=all&from=0&size=25&*`
        );
        await page.getByTestId('searchbar').fill(sameDomainName);
        await sameDomainSearch;

        await expect(
          drawer.getByTestId(`table-data-card_${sameDomainFqn}`)
        ).toBeVisible();

        // Scoped to the Data Product's domain, so a cross-domain asset is not
        // offered.
        const otherDomainSearch = page.waitForResponse(
          `/api/v1/search/query?q=${encodeURIComponent(
            otherDomainName
          )}&index=all&from=0&size=25&*`
        );
        await page.getByTestId('searchbar').fill(otherDomainName);
        await otherDomainSearch;

        await expect(
          drawer.getByTestId(`table-data-card_${otherDomainFqn}`)
        ).not.toBeVisible();
      }
    );
  }
);
