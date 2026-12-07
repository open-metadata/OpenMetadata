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
import { SearchSourceAlias } from '../interface/search.interface';
import { getEntityBreadcrumbItems } from './EntityBreadcrumbIconUtils';

describe('getEntityBreadcrumbItems', () => {
  it('gives each crumb a unique id when names repeat or are missing', () => {
    const items = getEntityBreadcrumbItems({
      entityType: 'table',
      name: 'orders',
      fullyQualifiedName: 'default.default.default.orders',
      service: { id: 's', type: 'databaseService', name: 'default' },
      database: { id: 'd', type: 'database', name: 'default' },
      databaseSchema: { id: 'ds', type: 'databaseSchema', name: 'default' },
    } as unknown as SearchSourceAlias);

    const ids = items.map((item) => item.id);

    expect(ids.length).toBeGreaterThan(1);
    expect(new Set(ids).size).toBe(ids.length);
  });
});
