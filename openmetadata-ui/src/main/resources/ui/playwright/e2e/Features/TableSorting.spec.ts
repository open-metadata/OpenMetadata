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
import { DataTypeTopic } from '../../../src/generated/entity/data/apiEndpoint';
import { migratedTo } from '../../constant/migration';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DatabaseSchemaClass } from '../../support/entity/DatabaseSchemaClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { FileClass } from '../../support/entity/FileClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { performAdminLogin } from '../../utils/admin';
import {
  getApiContext,
  redirectToHomePage,
  testTableSorting,
  uuid,
} from '../../utils/common';
import { waitForSearchIndexed } from '../../utils/polling';
import { test } from '../fixtures/pages';

const DQ_PIPELINE_SORT = migratedTo.split(
  'src/components/Settings/Services/Ingestion/IngestionPipelineList/IngestionPipelineList.browser.test.tsx',
  'IngestionPipelineSortIT#test_listSortedByDisplayName_descending'
);

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

test.describe('Table Sorting', () => {
  test.describe('Database Schema page', () => {
    test(
      'Database Schema page should have sorting on name column',
      migratedTo.browser(
        'src/pages/DatabaseDetailsPage/DatabaseSchemaTable.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const database = EntityDataClass.database.get();
        const schema = new DatabaseSchemaClass();

        schema.service.name = database.service.name;
        schema.database.name = database.entity.name;
        schema.database.service = database.service.name;
        schema.entity.database = database.entity.fullyQualifiedName;

        const schemaResponse = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.DatabaseSchema}`,
          {
            data: schema.entity,
          }
        );
        schema.entityResponseData = await schemaResponse.json();

        await page.goto(`/database/${database.entity.fullyQualifiedName}`, {
          waitUntil: 'domcontentloaded',
        });
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test(
    'Services page should have sorting on name column',
    migratedTo.browser('src/pages/ServicesPage/ServicesPage.browser.test.tsx'),
    async ({ page }) => {
      await page.goto('/settings/services/databases', {
        waitUntil: 'domcontentloaded',
      });
      await testTableSorting(page, 'Name');
    }
  );

  test.describe('API Endpoint page', () => {
    test(
      'API Endpoint page should have sorting on name column',
      migratedTo.browser(
        'src/pages/APICollectionPage/APIEndpointsTab.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const apiEndpoint1 = EntityDataClass.apiEndpoint1.get();
        const apiEndpoint2 = new ApiEndpointClass();

        apiEndpoint2.service.name = apiEndpoint1.service.name;
        apiEndpoint2.apiCollection.name = apiEndpoint1.apiCollection.name;
        apiEndpoint2.apiCollection.service = apiEndpoint1.service.name;
        apiEndpoint2.entity.apiCollection = `${apiEndpoint1.service.name}.${apiEndpoint1.apiCollection.name}`;

        const apiEndpoint2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.API_ENDPOINT}`,
          {
            data: apiEndpoint2.entity,
          }
        );
        apiEndpoint2.entityResponseData = await apiEndpoint2Response.json();

        await page.goto(
          `/apiCollection/${apiEndpoint1.apiCollection.fullyQualifiedName}`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('API Endpoint schema', () => {
    const apiEndpoint2 = new ApiEndpointClass();

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      const apiEndpoint1 = EntityDataClass.apiEndpoint1.get();

      apiEndpoint2.service.name = apiEndpoint1.service.name;
      apiEndpoint2.apiCollection.name = apiEndpoint1.apiCollection.name;
      apiEndpoint2.apiCollection.service = apiEndpoint1.service.name;
      apiEndpoint2.entity.apiCollection = `${apiEndpoint1.service.name}.${apiEndpoint1.apiCollection.name}`;
      apiEndpoint2.entity.requestSchema = {
        schemaType: 'JSON',
        schemaFields: [
          { name: 'alpha', dataType: DataTypeTopic.String, tags: [] },
          { name: 'beta', dataType: DataTypeTopic.String, tags: [] },
          { name: 'gamma', dataType: DataTypeTopic.String, tags: [] },
        ],
      };

      const apiEndpoint2Response = await apiContext.post(
        `/api/v1/${EntityTypeEndpoint.API_ENDPOINT}`,
        { data: apiEndpoint2.entity }
      );
      apiEndpoint2.entityResponseData = await apiEndpoint2Response.json();

      await afterAction();
    });

    test(
      'should have sorting on name column',
      migratedTo.browser(
        'src/components/APIEndpoint/APIEndpointSchema/APIEndpointSchema.browser.test.tsx'
      ),
      async ({ page }) => {
        await page.goto(
          `/apiEndpoint/${apiEndpoint2.entityResponseData.fullyQualifiedName}`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');
      }
    );
  });

  test.describe('Database Schema Tables tab', () => {
    test(
      'Database Schema Tables tab should have sorting on name column',
      migratedTo.browser(
        'src/pages/DatabaseSchemaPage/SchemaTablesTab.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const table1 = EntityDataClass.table1.get();
        const table2 = new TableClass();

        table2.service.name = table1.service.name;
        table2.database.name = table1.database.name;
        table2.database.service = table1.service.name;
        table2.schema.name = table1.schema.name;
        table2.schema.database = `${table1.service.name}.${table1.database.name}`;
        table2.entity.databaseSchema = table1.schema.fullyQualifiedName;

        const table2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.Table}`,
          {
            data: table2.entity,
          }
        );
        table2.entityResponseData = await table2Response.json();

        await page.goto(`/databaseSchema/${table1.schema.fullyQualifiedName}`, {
          waitUntil: 'domcontentloaded',
        });
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('Data Observability services page', () => {
    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      const createTestSuiteWithPipeline = async () => {
        const testSuite = await apiContext
          .post('/api/v1/dataQuality/testSuites', {
            data: { name: `pw-sort-suite-${uuid()}` },
          })
          .then((res) => res.json());

        const pipeline = await apiContext
          .post('/api/v1/services/ingestionPipelines', {
            data: {
              airflowConfig: {},
              name: `pw-sort-pipeline-${uuid()}`,
              pipelineType: 'TestSuite',
              service: { id: testSuite.id, type: 'testSuite' },
              sourceConfig: {
                config: {
                  type: 'TestSuite',
                },
              },
            },
          })
          .then((res) => res.json());

        return { testSuite, pipeline };
      };

      await Promise.all([
        createTestSuiteWithPipeline(),
        createTestSuiteWithPipeline(),
      ]);

      await afterAction();
    });

    test(
      'should have sorting on name column',
      {
        tag: ['@ingestion', ...DQ_PIPELINE_SORT.tag],
        annotation: DQ_PIPELINE_SORT.annotation,
      },
      async ({ page }) => {
        await page.goto('/settings/services/dataObservability?tab=pipelines', {
          waitUntil: 'domcontentloaded',
        });
        await testTableSorting(page, 'Name', 1);
      }
    );
  });

  test.describe('Data Models Table', () => {
    test(
      'Data Models Table should have sorting on name column',
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/ServiceDataModels.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const dataModel1 = EntityDataClass.dashboardDataModel1.get();
        const dataModel2 = new DashboardDataModelClass();

        dataModel2.service.name = dataModel1.service.name;
        dataModel2.entity.service = dataModel1.service.fullyQualifiedName;

        const dataModel2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.DataModel}`,
          {
            data: dataModel2.entity,
          }
        );
        dataModel2.entityResponseData = await dataModel2Response.json();

        await page.goto(
          `/service/dashboardServices/${dataModel1.service.name}/data-model`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('Stored Procedure Table', () => {
    test(
      'Stored Procedure Table should have sorting on name column',
      migratedTo.browser(
        'src/pages/StoredProcedure/StoredProcedureTab.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const storedProcedure1 = EntityDataClass.storedProcedure1.get();
        const storedProcedure2 = new StoredProcedureClass();

        storedProcedure2.service.name = storedProcedure1.service.name;
        storedProcedure2.database.name = storedProcedure1.database.name;
        storedProcedure2.database.service = storedProcedure1.service.name;
        storedProcedure2.schema.name = storedProcedure1.schema.name;
        storedProcedure2.schema.database = `${storedProcedure1.service.name}.${storedProcedure1.database.name}`;
        storedProcedure2.entity.databaseSchema =
          storedProcedure1.schema.fullyQualifiedName;

        const storedProcedure2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.StoreProcedure}`,
          {
            data: storedProcedure2.entity,
          }
        );
        storedProcedure2.entityResponseData =
          await storedProcedure2Response.json();

        await page.goto(
          `/databaseSchema/${storedProcedure1.schema.fullyQualifiedName}/stored_procedure`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('Topics Table', () => {
    test(
      'Topics Table should have sorting on name column',
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/ServiceTopics.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const topic1 = EntityDataClass.topic1.get();
        const topic2 = new TopicClass();

        topic2.service.name = topic1.service.name;
        topic2.entity.service = topic1.service.fullyQualifiedName;

        const topic2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.Topic}`,
          {
            data: topic2.entity,
          }
        );
        topic2.entityResponseData = await topic2Response.json();

        await page.goto(
          `/service/messagingServices/${topic1.service.name}/topics`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('Drives Service Files Table', () => {
    test(
      'Drives Service Files Table should have sorting on name column',
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/DriveServiceFiles.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const file1 = EntityDataClass.file1.get();
        const rootFiles = [new FileClass(), new FileClass()];

        await Promise.all(
          rootFiles.map(async (file) => {
            file.service.name = file1.service.name;
            file.entity.service = file1.service.fullyQualifiedName;

            const response = await apiContext.post(
              `/api/v1/${EntityTypeEndpoint.File}`,
              {
                data: {
                  name: file.entity.name,
                  description: file.entity.description,
                  service: file.entity.service,
                },
              }
            );
            file.entityResponseData = await response.json();
          })
        );
        await Promise.all(
          rootFiles.map((file) =>
            waitForSearchIndexed(
              apiContext,
              file.entityResponseData.fullyQualifiedName,
              'file_search_index'
            )
          )
        );

        await page.goto(`/service/driveServices/${file1.service.name}/files`, {
          waitUntil: 'domcontentloaded',
        });
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });

  test.describe('Drives Service Spreadsheets Table', () => {
    test(
      'Drives Service Spreadsheets Table should have sorting on name column',
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/DriveServiceSpreadsheets.browser.test.tsx'
      ),
      async ({ page }) => {
        const { afterAction, apiContext } = await getApiContext(page);
        const spreadsheet1 = EntityDataClass.spreadsheet1.get();
        const spreadsheet2 = new SpreadsheetClass();

        spreadsheet2.service.name = spreadsheet1.service.name;
        spreadsheet2.entity.service = spreadsheet1.service.fullyQualifiedName;

        const spreadsheet2Response = await apiContext.post(
          `/api/v1/${EntityTypeEndpoint.Spreadsheet}`,
          {
            data: {
              name: spreadsheet2.entity.name,
              description: spreadsheet2.entity.description,
              service: spreadsheet2.entity.service,
            },
          }
        );
        spreadsheet2.entityResponseData = await spreadsheet2Response.json();

        await page.goto(
          `/service/driveServices/${spreadsheet1.service.name}/spreadsheets`,
          { waitUntil: 'domcontentloaded' }
        );
        await testTableSorting(page, 'Name');

        await afterAction();
      }
    );
  });
});
