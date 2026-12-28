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

import { SEMANTIC_TAG_OPERATORS } from '../../constants/DataContract.constants';
import { EntityReferenceFields } from '../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../enums/search.enum';
import { t } from '../i18next/LocalUtil';
import jsonLogicSearchClassBase from '../JSONLogicSearchClassBase';
import {
  HAS_PARENT_OPERATOR,
  withParentFetch,
} from '../queryBuilder/hasParent';
import { withGlossaryTermField } from '../queryBuilderWidgets/glossaryTermQueryField';
import { getTermQuery } from '../SearchPureUtils';

// Kept apart from DataContractUtils: this is the only contract helper that
// needs the query builder, and DataContractUtils is imported by the contract
// status badge in every entity header.
export const getSematicRuleFields = () => {
  const allFields = jsonLogicSearchClassBase.getCommonConfig();

  const tagField = {
    label: t('label.tag-plural'),
    type: '!group',
    mode: 'some',
    // Registered before the Glossary Term and Tier aliases, so a rule loaded from JSON Logic alone
    // (no stored tree) opens `{"var":"tags"}` in Tags, the only field with Has parent.
    fieldName: 'tags',
    defaultField: 'tagFQN',
    subfields: {
      tagFQN: {
        label: 'Tags',
        type: 'multiselect',
        defaultOperator: 'array_contains',
        mainWidgetProps: jsonLogicSearchClassBase.mainWidgetProps,
        operators: [...SEMANTIC_TAG_OPERATORS, HAS_PARENT_OPERATOR],
        fieldSettings: {
          asyncFetch: jsonLogicSearchClassBase.searchAutocomplete({
            searchIndex: SearchIndex.TAG,
            fieldName: 'fullyQualifiedName',
            fieldLabel: 'fullyQualifiedName',
            queryFilter: getTermQuery({}, 'must_not', undefined, {
              wildcardMustNotQueries: {
                fullyQualifiedName: ['Certification.*', 'Tier.*'],
              },
            }),
          }),
          ...withParentFetch(jsonLogicSearchClassBase.autoCompleteTagParent),
          useAsyncSearch: true,
        },
      },
    },
  };

  const glossaryTermField = {
    label: t('label.glossary-term'),
    type: '!group',
    mode: 'some',
    fieldName: 'tags',
    defaultField: 'tagFQN',
    subfields: {
      tagFQN: {
        label: 'Tags',
        type: 'multiselect',
        defaultOperator: 'array_contains',
        mainWidgetProps: jsonLogicSearchClassBase.mainWidgetProps,
        operators: SEMANTIC_TAG_OPERATORS,
        fieldSettings: withGlossaryTermField({
          asyncFetch: jsonLogicSearchClassBase.searchAutocomplete({
            searchIndex: SearchIndex.GLOSSARY_TERM,
            fieldName: 'fullyQualifiedName',
            fieldLabel: 'name',
          }),
          useAsyncSearch: true,
        }),
      },
    },
  };

  const tierField = {
    label: t('label.tier'),
    type: '!group',
    mode: 'some',
    fieldName: 'tags',
    defaultField: 'tagFQN',
    subfields: {
      tagFQN: {
        label: 'Tags',
        type: 'multiselect',
        defaultOperator: 'array_contains',
        mainWidgetProps: jsonLogicSearchClassBase.mainWidgetProps,
        operators: SEMANTIC_TAG_OPERATORS,
        fieldSettings: {
          asyncFetch: jsonLogicSearchClassBase.autoCompleteTier,
          useAsyncSearch: true,
        },
      },
    },
  };

  delete allFields[EntityReferenceFields.EXTENSION];
  delete allFields[EntityReferenceFields.SERVICE];
  delete allFields[EntityReferenceFields.NAME];

  allFields[EntityReferenceFields.TAG] = tagField;
  allFields[EntityReferenceFields.GLOSSARY_TERM] = glossaryTermField;
  allFields[EntityReferenceFields.TIER] = tierField;

  return allFields;
};
