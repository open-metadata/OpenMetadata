/*
 *  Copyright 2023 Collate.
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
import { readFileSync } from 'fs';
import { join } from 'path';
import { EntityType } from '../enums/entity.enum';
import {
  columnSorter,
  dataTypeSorter,
  DISPLAY_NAME_SORT_BY,
  fromTableSortOrder,
  getColumnSorter,
  getNameSortParams,
  parseNameSortOrder,
  toChildFieldSortBy,
  toPageableTotal,
  toTableSortOrder,
} from './EntitySortUtils';

describe('EntitySortUtils unit tests', () => {
  describe('toPageableTotal', () => {
    it('keeps totals the search window can page through', () => {
      expect(toPageableTotal(42)).toBe(42);
      expect(toPageableTotal(10000)).toBe(10000);
    });

    it('caps totals past the search window so the pager offers no unreachable pages', () => {
      expect(toPageableTotal(25000)).toBe(10000);
    });
  });

  describe('columnSorter method', () => {
    it('columnSorter method should return 1 if the 2nd column should be come before 1st column', () => {
      const result = columnSorter({ name: 'name2' }, { name: 'name1' });

      expect(result).toBe(1);
    });

    it('columnSorter method should return -1 if the 1st column should be come before 2nd column', () => {
      const result = columnSorter({ name: 'name1' }, { name: 'name2' });

      expect(result).toBe(-1);
    });
  });

  describe('getColumnSorter', () => {
    type TestType = { name: string };

    it('should return -1 if the 1st value should be before 2nd value', () => {
      const sorter = getColumnSorter<TestType, 'name'>('name');
      const item1 = { name: 'abc' };
      const item2 = { name: 'xyz' };

      expect(sorter(item1, item2)).toBe(-1);
    });

    it('should return 0 when both values are the same', () => {
      const sorter = getColumnSorter<TestType, 'name'>('name');
      const item1 = { name: 'abc' };
      const item2 = { name: 'abc' };

      expect(sorter(item1, item2)).toBe(0);
    });

    it('should return 1 if the 1st value should be after 2nd value', () => {
      const sorter = getColumnSorter<TestType, 'name'>('name');
      const item1 = { name: 'abc' };
      const item2 = { name: 'xyz' };

      expect(sorter(item2, item1)).toBe(1);
    });

    it('should return 1 if the 1st value should be after 2nd value for alphanumeric values', () => {
      const sorter = getColumnSorter<TestType, 'name'>('name');
      const item1 = { name: 'abc10' };
      const item2 = { name: 'abc20' };

      expect(sorter(item2, item1)).toBe(1);
    });

    it('orders a missing value before every string', () => {
      const sorter = getColumnSorter<{ type?: string }, 'type'>('type');
      const rows = [{ type: 'Line' }, {}, { type: 'Bar' }];

      expect([...rows].sort(sorter)).toEqual([
        {},
        { type: 'Bar' },
        { type: 'Line' },
      ]);
    });
  });

  describe('dataTypeSorter', () => {
    it('orders by the shown type, falling back to dataType without a display type', () => {
      const fields = [
        { dataType: 'VARCHAR', dataTypeDisplay: 'varchar(255)' },
        { dataType: 'INT' },
        { dataType: 'BOOLEAN', dataTypeDisplay: '' },
        { dataType: 'DATE', dataTypeDisplay: 'date' },
      ];

      expect([...fields].sort(dataTypeSorter).map((f) => f.dataType)).toEqual([
        'BOOLEAN',
        'DATE',
        'INT',
        'VARCHAR',
      ]);
    });

    it('treats a field with no type as the lowest value', () => {
      expect(dataTypeSorter({}, { dataType: 'INT' })).toBeLessThan(0);
      expect(dataTypeSorter({}, {})).toBe(0);
    });
  });

  describe('columnSorter by the label shown', () => {
    it('orders by display name, falling back to name when it is empty', () => {
      const rows = [
        { name: '0121e59d', displayName: 'Revenue' },
        { name: 'alpha' },
        { name: '77ab', displayName: 'Beta report' },
      ];

      expect([...rows].sort(columnSorter).map((row) => row.name)).toEqual([
        'alpha',
        '77ab',
        '0121e59d',
      ]);
    });
  });

  describe('Name sort helpers', () => {
    it('accepts only asc or desc from the URL', () => {
      expect(parseNameSortOrder('asc')).toBe('asc');
      expect(parseNameSortOrder('desc')).toBe('desc');
      expect(parseNameSortOrder('name')).toBeUndefined();
      expect(parseNameSortOrder(undefined)).toBeUndefined();
    });

    it('round-trips between the URL order and the table order', () => {
      expect(toTableSortOrder('asc')).toBe('ascend');
      expect(toTableSortOrder('desc')).toBe('descend');
      expect(toTableSortOrder(undefined)).toBeNull();
      expect(fromTableSortOrder('ascend')).toBe('asc');
      expect(fromTableSortOrder('descend')).toBe('desc');
      expect(fromTableSortOrder(null)).toBeUndefined();
    });

    it('asks a REST list for the display-name order only while a Name sort is set', () => {
      expect(getNameSortParams('asc')).toEqual({
        sortBy: 'displayName',
        sortOrder: 'asc',
      });
      expect(getNameSortParams('desc')).toEqual({
        sortBy: 'displayName',
        sortOrder: 'desc',
      });
      expect(getNameSortParams(undefined)).toEqual({});
    });

    it('sends the display-name order for an alphabetical child-field sort only', () => {
      expect(toChildFieldSortBy('name')).toBe(DISPLAY_NAME_SORT_BY);
      expect(toChildFieldSortBy('ordinalPosition')).toBe('ordinalPosition');
    });
  });
});

// ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
// A keyword search on a Name-sorted list orders its hits by displayName.keyword; a case-sensitive
// keyword would order them differently from the lower-cased REST pages of the same list.
describe('indexes a Name-sorted keyword search reads', () => {
  const SPEC_RESOURCES = join(
    __dirname,
    '../../../../../../../openmetadata-spec/src/main/resources'
  );
  const readSpecJson = (path: string) =>
    JSON.parse(readFileSync(join(SPEC_RESOURCES, path), 'utf8'));
  const indexMapping: Record<string, { indexMappingFile: string }> =
    readSpecJson('elasticsearch/indexMapping.json');

  it.each([
    EntityType.DATABASE,
    EntityType.DATABASE_SCHEMA,
    EntityType.TABLE,
    EntityType.STORED_PROCEDURE,
    EntityType.TOPIC,
    EntityType.DASHBOARD,
    EntityType.DASHBOARD_DATA_MODEL,
    EntityType.PIPELINE,
    EntityType.MLMODEL,
    EntityType.CONTAINER,
    EntityType.SEARCH_INDEX,
    EntityType.API_COLLECTION,
    EntityType.API_ENDPOINT,
    EntityType.DIRECTORY,
    EntityType.FILE,
    EntityType.SPREADSHEET,
  ])(
    'map %s displayName.keyword case-insensitively in every language',
    (type) => {
      const mappingFile = indexMapping[type]?.indexMappingFile;

      expect(mappingFile).toBeDefined();

      ['en', 'jp', 'ko', 'ru', 'zh'].forEach((language) => {
        const { mappings } = readSpecJson(
          mappingFile.replace('%s', language).replace(/^\//, '')
        );

        expect({
          language,
          normalizer:
            mappings.properties.displayName?.fields?.keyword?.normalizer,
        }).toEqual({ language, normalizer: 'lowercase_normalizer' });
      });
    }
  );
});
