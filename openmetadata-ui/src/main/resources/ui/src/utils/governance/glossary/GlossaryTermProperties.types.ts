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

import {
  EffectiveGlossaryTermProperty,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { EntityReference } from '../../../generated/entity/type';
import {
  GlossaryTermProperty,
  GlossaryTermPropertyDatatype,
} from '../../../generated/type/glossaryTermProperty';

/** `value` edits only the term's own value of a definition declared elsewhere. */
export type GlossaryTermPropertyMode = 'new' | 'edit' | 'value';

/** The two entities that declare property definitions. */
export type GlossaryPropertyOwnerType = 'glossary' | 'glossaryTerm';

export type GlossaryTermWithProperties = Pick<
  GlossaryTerm,
  | 'id'
  | 'name'
  | 'fullyQualifiedName'
  | 'propertyDefinitions'
  | 'propertyValues'
  | 'effectiveProperties'
>;

export interface GlossaryTermPropertyDraft {
  displayName: string;
  datatype: GlossaryTermPropertyDatatype;
  enumValuesText: string;
  entityTypes: string[];
  value: string;
  description: string;
  required: boolean;
  /** Term definitions only; a glossary definition always applies to every term. */
  inheritable: boolean;
  multiValued: boolean;
}

export interface GlossaryTermPropertyError {
  key: string;
  values?: Record<string, string | number>;
}

export type GlossaryTermPropertyDraftErrors = Partial<
  Record<
    'displayName' | 'enumValues' | 'entityTypes' | 'value',
    GlossaryTermPropertyError
  >
>;

export type GlossaryTermPropertySource =
  | { kind: 'declared' }
  | { kind: 'glossary' }
  | { kind: 'ancestor'; from: string };

export interface GlossaryTermPropertyCounts {
  own: number;
  fromTerms: number;
  fromGlossary: number;
  /** Properties the term stores a value for. */
  set: number;
  /** Required properties the term stores no value for. */
  missing: number;
}

export interface GlossaryTermPropertyRow extends GlossaryTermPropertyDraft {
  rowId: string;
}

/** A definition a new term gets from its glossary or ancestors; it has no value yet. */
export type InheritedPropertyEntry = Pick<
  EffectiveGlossaryTermProperty,
  'property' | 'declaredBy'
>;

export interface GlossaryTermPropertyValueInputProps {
  property: Pick<
    GlossaryTermProperty,
    'datatype' | 'enumValues' | 'multiValued' | 'entityTypes'
  >;
  value: string;
  label: string;
  isRequired?: boolean;
  /** Entities that `value` names, for labelling an `entityReference` selection. */
  references?: EntityReference[];
  error?: GlossaryTermPropertyError;
  testId: string;
  onChange: (value: string) => void;
}

export interface GlossaryTermPropertyValueFieldProps
  extends GlossaryTermPropertyValueInputProps {
  errorMessage?: string;
}

/** What a change does to other terms, shown for confirmation before it is saved. */
export interface GlossaryTermPropertyImpactItem {
  kind: 'required' | 'inheritance';
  count: number;
  sample: EntityReference[];
}
