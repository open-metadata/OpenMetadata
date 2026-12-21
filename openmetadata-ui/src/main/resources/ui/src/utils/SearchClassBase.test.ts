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
import {
  API_ENDPOINT_DROPDOWN_ITEMS,
  COMMON_DROPDOWN_ITEMS,
  CONTAINER_DROPDOWN_ITEMS,
  DASHBOARD_DATA_MODEL_TYPE,
  DASHBOARD_DROPDOWN_ITEMS,
  DATA_PRODUCT_DROPDOWN_ITEMS,
  GLOSSARY_DROPDOWN_ITEMS,
  ML_MODEL_DROPDOWN_ITEMS,
  PIPELINE_DROPDOWN_ITEMS,
  SEARCH_INDEX_DROPDOWN_ITEMS,
  TABLE_DROPDOWN_ITEMS,
  TAG_DROPDOWN_ITEMS,
  TOPIC_DROPDOWN_ITEMS,
} from '../constants/AdvancedSearch.constants';
import { EntityFields } from '../enums/AdvancedSearch.enum';
import { EntityType } from '../enums/entity.enum';
import { ExplorePageTabs } from '../enums/Explore.enum';
import { SearchIndex } from '../enums/search.enum';
import { Chart } from '../generated/entity/data/chart';
import { PageType } from '../interface/knowledge-center.interface';
import { getEntityLinkFromType } from './EntityLinkUtils';
import { SearchClassBase } from './SearchClassBase';
import { getTestSuiteDetailsPath, getTestSuiteFQN } from './TestSuiteUtils';

jest.mock('./TestSuiteUtils', () => ({
  getTestSuiteDetailsPath: jest.fn(),
  getTestSuiteFQN: jest.fn(),
}));

jest.mock('./EntityLinkUtils', () => ({
  getEntityLinkFromType: jest.fn(
    jest.requireActual<typeof import('./EntityLinkUtils')>('./EntityLinkUtils')
      .getEntityLinkFromType
  ),
}));

jest.mock('./EntityBreadcrumbPureUtils', () => ({
  getEntityBreadcrumbs: jest.fn(),
}));

jest.mock('./EntityNameUtils', () => ({
  getEntityName: jest.fn(),
}));

describe('SearchClassBase', () => {
  let searchClassBase: SearchClassBase;

  beforeEach(() => {
    searchClassBase = new SearchClassBase();
  });

  it('should map data contracts to their own search index both ways', () => {
    expect(
      searchClassBase.getEntityTypeSearchIndexMapping()[
        EntityType.DATA_CONTRACT
      ]
    ).toBe(SearchIndex.DATA_CONTRACT);
    expect(
      searchClassBase.getSearchIndexEntityTypeMapping()[
        SearchIndex.DATA_CONTRACT
      ]
    ).toBe(EntityType.DATA_CONTRACT);
  });

  it('should return the correct search index for each entity type', () => {
    const searchIndexMapping =
      searchClassBase.getEntityTypeSearchIndexMapping();

    expect(searchIndexMapping[EntityType.ALL]).toEqual(SearchIndex.ALL);
    expect(searchIndexMapping[EntityType.TABLE]).toEqual(SearchIndex.TABLE);
    expect(searchIndexMapping[EntityType.PIPELINE]).toEqual(
      SearchIndex.PIPELINE
    );
    expect(searchIndexMapping[EntityType.DASHBOARD]).toEqual(
      SearchIndex.DASHBOARD
    );
    expect(searchIndexMapping[EntityType.MLMODEL]).toEqual(SearchIndex.MLMODEL);
    expect(searchIndexMapping[EntityType.TOPIC]).toEqual(SearchIndex.TOPIC);
    expect(searchIndexMapping[EntityType.CONTAINER]).toEqual(
      SearchIndex.CONTAINER
    );
    expect(searchIndexMapping[EntityType.TAG]).toEqual(SearchIndex.TAG);
    expect(searchIndexMapping[EntityType.GLOSSARY_TERM]).toEqual(
      SearchIndex.GLOSSARY_TERM
    );
    expect(searchIndexMapping[EntityType.STORED_PROCEDURE]).toEqual(
      SearchIndex.STORED_PROCEDURE
    );
    expect(searchIndexMapping[EntityType.DASHBOARD_DATA_MODEL]).toEqual(
      SearchIndex.DASHBOARD_DATA_MODEL
    );
    expect(searchIndexMapping[EntityType.SEARCH_INDEX]).toEqual(
      SearchIndex.SEARCH_INDEX
    );
    expect(searchIndexMapping[EntityType.DATABASE_SERVICE]).toEqual(
      SearchIndex.DATABASE_SERVICE
    );
    expect(searchIndexMapping[EntityType.MESSAGING_SERVICE]).toEqual(
      SearchIndex.MESSAGING_SERVICE
    );
    expect(searchIndexMapping[EntityType.DASHBOARD_SERVICE]).toEqual(
      SearchIndex.DASHBOARD_SERVICE
    );
    expect(searchIndexMapping[EntityType.PIPELINE_SERVICE]).toEqual(
      SearchIndex.PIPELINE_SERVICE
    );
    expect(searchIndexMapping[EntityType.MLMODEL_SERVICE]).toEqual(
      SearchIndex.ML_MODEL_SERVICE
    );
    expect(searchIndexMapping[EntityType.STORAGE_SERVICE]).toEqual(
      SearchIndex.STORAGE_SERVICE
    );
    expect(searchIndexMapping[EntityType.SEARCH_SERVICE]).toEqual(
      SearchIndex.SEARCH_SERVICE
    );
    expect(searchIndexMapping[EntityType.DOMAIN]).toEqual(SearchIndex.DOMAIN);
    expect(searchIndexMapping[EntityType.DATA_PRODUCT]).toEqual(
      SearchIndex.DATA_PRODUCT
    );
    expect(searchIndexMapping[EntityType.DATABASE]).toEqual(
      SearchIndex.DATABASE
    );
    expect(searchIndexMapping[EntityType.DATABASE_SCHEMA]).toEqual(
      SearchIndex.DATABASE_SCHEMA
    );
    expect(searchIndexMapping[EntityType.API_SERVICE]).toEqual(
      SearchIndex.API_SERVICE
    );
    expect(searchIndexMapping[EntityType.API_COLLECTION]).toEqual(
      SearchIndex.API_COLLECTION
    );
    expect(searchIndexMapping[EntityType.API_ENDPOINT]).toEqual(
      SearchIndex.API_ENDPOINT
    );
    expect(searchIndexMapping[EntityType.METRIC]).toEqual(SearchIndex.METRIC);
  });

  it('should return dropdown item based on entity type', () => {
    const tableItems = searchClassBase.getDropDownItems(SearchIndex.TABLE);
    const topicItems = searchClassBase.getDropDownItems(SearchIndex.TOPIC);
    const dashboardItems = searchClassBase.getDropDownItems(
      SearchIndex.DASHBOARD
    );
    const pipelineItems = searchClassBase.getDropDownItems(
      SearchIndex.PIPELINE
    );
    const searchIndexItems = searchClassBase.getDropDownItems(
      SearchIndex.SEARCH_INDEX
    );
    const mlmodelsItems = searchClassBase.getDropDownItems(SearchIndex.MLMODEL);
    const containerItems = searchClassBase.getDropDownItems(
      SearchIndex.CONTAINER
    );
    const storedProcedureItems = searchClassBase.getDropDownItems(
      SearchIndex.STORED_PROCEDURE
    );
    const dashboardDataModelItems = searchClassBase.getDropDownItems(
      SearchIndex.DASHBOARD_DATA_MODEL
    );

    const glossaryTermItems = searchClassBase.getDropDownItems(
      SearchIndex.GLOSSARY_TERM
    );
    const tagItems = searchClassBase.getDropDownItems(SearchIndex.TAG);
    const dataProductItems = searchClassBase.getDropDownItems(
      SearchIndex.DATA_PRODUCT
    );
    const databaseItems = searchClassBase.getDropDownItems(
      SearchIndex.DATABASE
    );
    const databaseSchemaItems = searchClassBase.getDropDownItems(
      SearchIndex.DATABASE_SCHEMA
    );
    const apiEndpointItems = searchClassBase.getDropDownItems(
      SearchIndex.API_ENDPOINT
    );

    const apiCollectionItems = searchClassBase.getDropDownItems(
      SearchIndex.API_COLLECTION
    );

    expect(tableItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...TABLE_DROPDOWN_ITEMS,
    ]);

    expect(topicItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...TOPIC_DROPDOWN_ITEMS,
    ]);
    expect(apiEndpointItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...API_ENDPOINT_DROPDOWN_ITEMS,
    ]);
    expect(dashboardItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...DASHBOARD_DROPDOWN_ITEMS,
    ]);
    expect(pipelineItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...PIPELINE_DROPDOWN_ITEMS,
    ]);

    expect(mlmodelsItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...ML_MODEL_DROPDOWN_ITEMS,
    ]);

    expect(searchIndexItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...SEARCH_INDEX_DROPDOWN_ITEMS,
    ]);

    expect(containerItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...CONTAINER_DROPDOWN_ITEMS,
    ]);
    expect(storedProcedureItems).toEqual([...COMMON_DROPDOWN_ITEMS]);

    expect(dashboardDataModelItems).toEqual([
      ...COMMON_DROPDOWN_ITEMS,
      ...DASHBOARD_DATA_MODEL_TYPE,
    ]);
    expect(glossaryTermItems).toEqual(GLOSSARY_DROPDOWN_ITEMS);

    expect(tagItems).toEqual(TAG_DROPDOWN_ITEMS);

    expect(dataProductItems).toEqual(DATA_PRODUCT_DROPDOWN_ITEMS);

    expect(databaseItems).toEqual(COMMON_DROPDOWN_ITEMS);
    expect(databaseSchemaItems).toEqual(COMMON_DROPDOWN_ITEMS);
    expect(apiCollectionItems).toEqual(COMMON_DROPDOWN_ITEMS);
  });

  it('should expose the data product quick filter for asset indices', () => {
    const dataProductFilter = {
      label: 'label.data-product-plural',
      key: EntityFields.DATA_PRODUCT,
    };

    expect(searchClassBase.getDropDownItems(SearchIndex.TABLE)).toContainEqual(
      dataProductFilter
    );
    expect(
      searchClassBase.getDropDownItems(SearchIndex.DATA_ASSET)
    ).toContainEqual(dataProductFilter);
  });

  it('should return empty dropdown item based if index not related to explore items', () => {
    const dropdownItem = searchClassBase.getDropDownItems(SearchIndex.DOMAIN);

    expect(dropdownItem).toEqual([]);
  });

  // getEntityName
  it('should call getTestSuiteFQN if entity type is TestSuite', () => {
    searchClassBase.getEntityName({
      name: 'test.testSuite',
      displayName: 'Test.testSuite',
      entityType: EntityType.TEST_SUITE,
    });

    expect(getTestSuiteFQN).toHaveBeenCalled();
  });

  it('should not call getTestSuiteFQN if entity type is not TestSuite', () => {
    searchClassBase.getEntityName({
      name: 'table',
      displayName: 'Table',
      entityType: EntityType.TABLE,
    });

    expect(getTestSuiteFQN).not.toHaveBeenCalled();
  });

  // getEntityLink
  it('should call getTestSuiteDetailsPath if entity type is TestSuite', () => {
    searchClassBase.getEntityLink({
      fullyQualifiedName: 'test.testSuite',
      entityType: EntityType.TEST_SUITE,
      name: 'test',
    });

    expect(getTestSuiteDetailsPath).toHaveBeenCalled();
  });

  it('should call not getEntityLinkFromType entity type is Chart and there is no dashboard in it', () => {
    const result = searchClassBase.getEntityLink({
      id: '123',
      service: {
        id: '11',
        type: 'dashboard',
        fullyQualifiedName: 'superset',
        name: 'superset',
      },
      fullyQualifiedName: 'test.chart',
      entityType: EntityType.CHART,
      name: 'chart',
    } as Chart);

    expect(getEntityLinkFromType).not.toHaveBeenCalledWith();
    expect(result).toBe('/chart/test.chart');
  });

  it.each([
    ['https://example.com/holidays', 'https://example.com/holidays'],
    ['javascript:alert(1)', ''],
    ['data:text/html,<script>alert(1)</script>', ''],
  ])('links a quick link page with url %s to %p', (url, expected) => {
    const result = searchClassBase.getEntityLink({
      fullyQualifiedName: 'quickLink',
      entityType: EntityType.KNOWLEDGE_PAGE,
      name: 'quickLink',
      pageType: PageType.QUICK_LINK,
      page: { url },
    } as Parameters<typeof searchClassBase.getEntityLink>[0]);

    expect(result).toBe(expected);
  });

  it('links a Context Center file hit with an id and no FQN to its preview', () => {
    expect(
      searchClassBase.getEntityLink({
        entityType: EntityType.CONTEXT_FILE,
        id: 'file-123',
        name: 'guide.pdf',
      })
    ).toBe('/context-center/documents?document=file-123');
  });

  it('should not call getTestSuiteDetailsPath if entity type is not TestSuite', () => {
    searchClassBase.getEntityLink({
      fullyQualifiedName: 'test.testSuite',
      entityType: EntityType.TABLE,
      name: 'test',
    });

    expect(getTestSuiteDetailsPath).not.toHaveBeenCalled();
  });

  describe('getExploreTreeKey', () => {
    it.each([
      [ExplorePageTabs.TABLES, SearchIndex.DATABASE],
      [ExplorePageTabs.COLUMNS, SearchIndex.DATABASE],
      [ExplorePageTabs.DASHBOARDS, SearchIndex.DASHBOARD],
      [ExplorePageTabs.DASHBOARD_DATA_MODEL, SearchIndex.DASHBOARD],
      [ExplorePageTabs.CHARTS, SearchIndex.DASHBOARD],
      [ExplorePageTabs.PIPELINES, SearchIndex.PIPELINE],
      [ExplorePageTabs.TOPICS, SearchIndex.TOPIC],
      [ExplorePageTabs.API_COLLECTION, SearchIndex.API_COLLECTION],
      [ExplorePageTabs.API_ENDPOINT, SearchIndex.API_COLLECTION],
      [ExplorePageTabs.DIRECTORIES, SearchIndex.DIRECTORY],
      [ExplorePageTabs.FILES, SearchIndex.DIRECTORY],
      [ExplorePageTabs.GLOSSARY, 'Governance'],
      [ExplorePageTabs.TAG, 'Governance'],
      [ExplorePageTabs.METRIC, 'Governance'],
      [ExplorePageTabs.DATA_PRODUCT, 'Domain'],
    ])('expands the root that holds the %s tab (%s)', (tab, rootKey) => {
      expect(searchClassBase.getExploreTreeKey(tab)).toEqual([rootKey]);
    });

    it('falls back to Databases for a tab no root lists', () => {
      expect(
        searchClassBase.getExploreTreeKey('unknown' as ExplorePageTabs)
      ).toEqual([SearchIndex.DATABASE]);
    });
  });
});

it.each([
  'aiApplication',
  'llmModel',
  'mcpServer',
  'promptTemplate',
  'aiSkill',
])('offers %s in Browse Estate and global search', (entityType) => {
  const searchClassBase = new SearchClassBase();
  const group = searchClassBase
    .getExploreTree()
    .find(({ key }) => key === 'aiRegistry');

  expect(group?.children?.map(({ data }) => data?.entityType)).toContain(
    entityType
  );
  expect(
    searchClassBase.getGlobalSearchOptions().map(({ value }) => value)
  ).toContain(entityType);
});
