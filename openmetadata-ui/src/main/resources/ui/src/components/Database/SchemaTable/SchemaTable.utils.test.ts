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
import { getColumnFilterParams, getLastPage } from './SchemaTable.utils';

describe('getColumnFilterParams', () => {
  it('returns no params when no header filter is set', () => {
    expect(
      getColumnFilterParams({
        tags: [],
        glossaryTerms: [],
        missingDescription: false,
      })
    ).toEqual({});
  });

  it('joins tag filters and asks for hasDescription=false only when the description filter is set', () => {
    expect(
      getColumnFilterParams({
        tags: ['PII.Sensitive', 'PersonalData.Email'],
        glossaryTerms: ['Business.Revenue'],
        missingDescription: true,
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
      })
    ).toEqual({ hasDescription: false });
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
