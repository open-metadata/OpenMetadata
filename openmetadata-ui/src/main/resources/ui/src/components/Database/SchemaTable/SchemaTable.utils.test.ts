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
import { DataType } from '../../../generated/entity/data/table';
import {
  getColumnFilterParams,
  getDataTypeFilterOptions,
  getLastPage,
} from './SchemaTable.utils';

describe('getColumnFilterParams', () => {
  it('returns no params when no header filter is set', () => {
    expect(
      getColumnFilterParams({
        tags: [],
        glossaryTerms: [],
        missingDescription: false,
        dataTypes: [],
      })
    ).toEqual({});
  });

  it('joins tag filters and asks for hasDescription=false only when the description filter is set', () => {
    expect(
      getColumnFilterParams({
        tags: ['PII.Sensitive', 'PersonalData.Email'],
        glossaryTerms: ['Business.Revenue'],
        missingDescription: true,
        dataTypes: [],
      })
    ).toEqual({
      tags: 'PII.Sensitive,PersonalData.Email',
      glossaryTerms: 'Business.Revenue',
      hasDescription: false,
    });
  });

  it('sends hasDescription=false alone when it is the only filter', () => {
    expect(
      getColumnFilterParams({
        tags: [],
        glossaryTerms: [],
        missingDescription: true,
        dataTypes: [],
      })
    ).toEqual({ hasDescription: false });
  });

  it('joins the selected data types', () => {
    expect(
      getColumnFilterParams({
        tags: [],
        glossaryTerms: [],
        missingDescription: false,
        dataTypes: ['INT', 'BIGINT'],
      })
    ).toEqual({ dataTypes: 'INT,BIGINT' });
  });
});

describe('getDataTypeFilterOptions', () => {
  it('returns each distinct data type once, nested columns included, sorted', () => {
    expect(
      getDataTypeFilterOptions([
        { dataType: DataType.Varchar },
        {
          dataType: DataType.Struct,
          children: [
            { name: 'id', dataType: DataType.Int },
            { name: 'label', dataType: DataType.Varchar },
          ],
        },
        { dataType: DataType.Bigint },
      ])
    ).toEqual([
      { text: 'BIGINT', value: 'BIGINT' },
      { text: 'INT', value: 'INT' },
      { text: 'STRUCT', value: 'STRUCT' },
      { text: 'VARCHAR', value: 'VARCHAR' },
    ]);
  });

  it('returns no options when there are no columns', () => {
    expect(getDataTypeFilterOptions([])).toEqual([]);
  });
});

describe('getLastPage', () => {
  it('returns the page holding the last row', () => {
    expect(getLastPage(26, 25)).toBe(2);
    expect(getLastPage(25, 25)).toBe(1);
  });

  it('returns page 1 when there are no rows', () => {
    expect(getLastPage(0, 25)).toBe(1);
  });
});
