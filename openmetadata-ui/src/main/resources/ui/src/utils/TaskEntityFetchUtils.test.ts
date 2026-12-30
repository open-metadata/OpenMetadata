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
import { EntityType } from '../enums/entity.enum';
import { Table } from '../generated/entity/data/table';
import { getSearchIndexDetailsByFQN } from '../rest/SearchIndexAPI';
import { defaultFields as SearchIndexFields } from './SearchIndexUtils';
import { fetchEntityDetail, getBreadCrumbList } from './TaskEntityFetchUtils';

jest.mock('../rest/SearchIndexAPI', () => ({
  getSearchIndexDetailsByFQN: jest.fn().mockResolvedValue({ id: 'index-id' }),
}));

jest.mock('./ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

describe('fetchEntityDetail', () => {
  it('requests the task form fields for a search index', async () => {
    const setEntityData = jest.fn();

    fetchEntityDetail(EntityType.SEARCH_INDEX, 'svc.index', setEntityData);

    expect(getSearchIndexDetailsByFQN).toHaveBeenCalledWith('svc.index', {
      fields: SearchIndexFields,
    });

    await Promise.resolve();
    await Promise.resolve();

    expect(setEntityData).toHaveBeenCalledWith({ id: 'index-id' });
  });
});

describe('getBreadCrumbList', () => {
  it('names the database and schema crumbs without the quotes of a dotted name', () => {
    const table = {
      name: 'orders.v2',
      fullyQualifiedName: '"dot.svc"."dot.db"."dot.schema"."orders.v2"',
      columns: [],
      service: { id: 's', type: 'databaseService', name: 'dot.svc' },
      database: {
        id: 'd',
        type: 'database',
        name: 'dot.db',
        fullyQualifiedName: '"dot.svc"."dot.db"',
      },
      databaseSchema: {
        id: 'ds',
        type: 'databaseSchema',
        name: 'dot.schema',
        displayName: 'Dot Schema',
        fullyQualifiedName: '"dot.svc"."dot.db"."dot.schema"',
      },
    } as unknown as Table;

    const crumbNames = getBreadCrumbList(table, EntityType.TABLE).map(
      (crumb) => crumb.name
    );

    expect(crumbNames).toEqual([
      'dot.svc',
      'dot.db',
      'Dot Schema',
      'orders.v2',
    ]);
  });
});
