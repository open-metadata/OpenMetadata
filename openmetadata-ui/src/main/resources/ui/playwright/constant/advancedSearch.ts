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

import { AdvancedSearchSuggestionField } from './advancedSearch.interface';

// Database, Database Schema, Domains, Data Product, Tags and Tier left this
// list: AdvancedSearch.<Field>.browser.test.tsx picks their values from the
// suggestions the page fetched.
export const ADVANCED_SEARCH_SUGGESTION_FIELDS: AdvancedSearchSuggestionField[] =
  [
    {
      label: 'API Collection',
      searchIndex: 'apiCollection',
      fieldName: 'displayName.keyword',
      browserTest:
        'src/test/browser/advanced-search/AdvancedSearch.ApiCollection.browser.test.tsx',
    },
    {
      label: 'Glossary',
      searchIndex: 'glossary',
      fieldName: 'displayName.keyword',
      browserTest:
        'src/test/browser/advanced-search/AdvancedSearch.Glossary.browser.test.tsx',
    },
    {
      label: 'Certification',
      searchIndex: 'tag',
      fieldName: 'fullyQualifiedName',
      q: 'name:* AND classification.name:certification',
      browserTest:
        'src/test/browser/advanced-search/AdvancedSearch.Certification.browser.test.tsx',
    },
  ];
