/*
 *  Copyright 2022 Collate.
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

import { FormSelectItem } from '@openmetadata/ui-core-components';
import { UseFormReturn } from 'react-hook-form';
import { CreateGlossaryTerm } from '../../../generated/api/data/createGlossaryTerm';
import {
  GlossaryTerm,
  TagLabel,
  TermReference,
  TermRelation,
} from '../../../generated/entity/data/glossaryTerm';
import { EntityReference } from '../../../generated/type/entityLineage';
import {
  GlossaryTermPropertyRow,
  InheritedPropertyEntry,
} from '../../../utils/governance/glossary/GlossaryTermProperties.types';
import { GlossaryPickerValue } from '../../common/GlossaryTermPicker/GlossaryTagSuggestionUtils';
import { EntityReferenceOption } from '../AddGlossary/AddGlossary.interface';
import { GlossaryTermIntakeFormState } from '../hooks/useGlossaryTermIntakeForm';

// Live form values; `buildGlossaryTermSavePayload` shapes them for the API.
export interface GlossaryTermFormValues {
  name: string;
  displayName: string;
  description: string;
  tags: TagLabel[];
  synonyms: FormSelectItem[];
  relatedTerms: GlossaryPickerValue[];
  references: TermReference[];
  iconURL: string;
  color: string;
  mutuallyExclusive: boolean;
  owners: EntityReferenceOption[];
  reviewers: EntityReferenceOption[];
  // Intake-form custom properties, keyed by `getExtensionFormKey`.
  extensionFormValues?: Record<string, unknown>;
  // Properties the new term declares; only collected on create.
  propertyRows: GlossaryTermPropertyRow[];
  // Values for the properties the term gets from its glossary and ancestors, by name; only collected on create.
  appliedPropertyValues: Record<string, string>;
}

export interface AddGlossaryTermFormProps {
  // Whether the user may declare a property on the parent the term is created under.
  canCreateProperty?: boolean;
  editMode: boolean;
  form: UseFormReturn<GlossaryTermFormValues>;
  glossaryTerm?: GlossaryTerm;
  // What a new term gets from its glossary and ancestors, shown above the properties it declares.
  inheritedProperties?: InheritedPropertyEntry[];
  parentName?: string;
  intake: GlossaryTermIntakeFormState;
  onSubmit: (values: GlossaryTermFormValues) => Promise<void> | void;
}

export interface GlossaryTermForm {
  name: string;
  displayName: string;
  description: string;
  extension?: Record<string, unknown>;
  reviewers: EntityReference[];
  relatedTerms: TermRelation[] | undefined;
  references: TermReference[] | undefined;
  synonyms: string[];
  mutuallyExclusive: boolean;
  tags: TagLabel[];
  owners: EntityReference[];
  style: GlossaryTerm['style'];
  propertyDefinitions?: CreateGlossaryTerm['propertyDefinitions'];
  propertyValues?: CreateGlossaryTerm['propertyValues'];
}
