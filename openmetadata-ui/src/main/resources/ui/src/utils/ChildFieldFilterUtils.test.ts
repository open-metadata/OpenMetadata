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
import { getTagFilterParams } from './ChildFieldFilterUtils';

describe('getTagFilterParams', () => {
  it('returns no params when nothing is selected', () => {
    expect(getTagFilterParams({ tags: [], glossaryTerms: [] })).toEqual({});
  });

  it('joins the selected tags and glossary terms', () => {
    expect(
      getTagFilterParams({
        tags: ['PII.Sensitive', 'PersonalData.Email'],
        glossaryTerms: ['Business.Revenue'],
      })
    ).toEqual({
      tags: 'PII.Sensitive,PersonalData.Email',
      glossaryTerms: 'Business.Revenue',
    });
  });
});
