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
import { EntityReferenceFields } from '../enums/AdvancedSearch.enum';
import { SearchIndex } from '../enums/search.enum';

export const GLOSSARY_ENTITY_FIELDS_KEYS: EntityReferenceFields[] = [
  EntityReferenceFields.REVIEWERS,
  EntityReferenceFields.SYNONYMS,
  EntityReferenceFields.RELATED_TERMS,
  EntityReferenceFields.PROVIDER,
];

export const TABLE_ENTITY_FIELDS_KEYS: EntityReferenceFields[] = [
  EntityReferenceFields.DATABASE,
  EntityReferenceFields.DATABASE_SCHEMA,
  EntityReferenceFields.TABLE_TYPE,
  EntityReferenceFields.TEST_SUITE,
  EntityReferenceFields.COLUMN_TAG,
];

export const COMMON_ENTITY_FIELDS_KEYS: EntityReferenceFields[] = [
  EntityReferenceFields.SERVICE,
  EntityReferenceFields.OWNERS,
  EntityReferenceFields.DISPLAY_NAME,
  EntityReferenceFields.NAME,
  EntityReferenceFields.DESCRIPTION,
  EntityReferenceFields.TAG,
  EntityReferenceFields.TIER,
  EntityReferenceFields.TAG_CLASSIFICATION,
  EntityReferenceFields.TERM_GLOSSARY,
  EntityReferenceFields.DOMAIN,
  EntityReferenceFields.DATA_PRODUCTS,
  EntityReferenceFields.EXTENSION,
  EntityReferenceFields.UPDATED_AT,
  EntityReferenceFields.UPDATED_BY,
  EntityReferenceFields.VERSION,
  EntityReferenceFields.ENTITY_STATUS,
];

// "Glossary Any in X" on a glossary or term rule reads as "belongs to X", and "Classification Any in X" on a tag rule
// the same way, but both fields check the entity's own tags, so they are not offered where the entity sits in that
// hierarchy itself. ADR:2026-12-16-classification-and-glossary-conditions-store-plain-jsonlogic-over-tags
export const TAG_PARENT_FIELDS_HIDDEN_FOR: Partial<
  Record<EntityReferenceFields, SearchIndex[]>
> = {
  [EntityReferenceFields.TAG_CLASSIFICATION]: [SearchIndex.TAG],
  [EntityReferenceFields.TERM_GLOSSARY]: [
    SearchIndex.GLOSSARY,
    SearchIndex.GLOSSARY_TERM,
  ],
};

export const DATA_PRODUCT_ENTITY_FIELDS_KEYS: EntityReferenceFields[] = [
  EntityReferenceFields.ASSETS_COUNT,
  EntityReferenceFields.OUTPUT_PORTS_COUNT,
];

export const KNOWLEDGE_PAGE_ENTITY_FIELDS_KEYS: EntityReferenceFields[] = [
  EntityReferenceFields.REVIEWERS,
  EntityReferenceFields.UPDATED_BY,
];
