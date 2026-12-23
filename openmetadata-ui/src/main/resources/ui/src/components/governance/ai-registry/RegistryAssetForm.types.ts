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
import type { FormSelectItem } from '@openmetadata/ui-core-components';
import type { SearchIndex } from '../../../enums/search.enum';
import type { AISkillFile } from '../../../generated/entity/ai/aiSkill';
import type { MCPTool } from '../../../generated/entity/ai/mcpServer';
import type { EntityReference } from '../../../generated/type/entityReference';
import type {
  RegistryAsset,
  RegistryAssetType,
} from '../../../rest/aiRegistryAPI';

export type RegistryField = {
  path: string;
  label: string;
  kind?:
    | 'paragraph'
    | 'choice'
    | 'flags'
    | 'choices'
    | 'references'
    | 'reference'
    | 'boolean'
    | 'tools'
    | 'files'
    | 'integer'
    | 'lines'
    | 'variables';
  choices?: string[];
  defaultChoice?: string;
  indices?: SearchIndex[];
  required?: boolean;
  immutable?: boolean;
  createAsFqn?: boolean;
  euAssessment?: boolean;
  /** Takes half the row; consecutive halves share it. */
  half?: boolean;
  /** A short choice shown as a segmented control instead of a select. */
  segments?: boolean;
  /** Monospace text, for prompts and instructions. */
  code?: boolean;
  placeholder?: string;
  hint?: string;
};

export interface RegistryStep {
  label: string;
  fields: RegistryField[];
  /** Optional fields kept in a section that opens on demand. */
  more?: { label: string; fields: RegistryField[] };
}

export interface RegistryOption extends FormSelectItem {
  value?: EntityReference;
}

export interface RegistryValues {
  [key: string]:
    | string
    | number
    | boolean
    | RegistryOption
    | Record<string, unknown>
    | object[]
    | undefined
    | null;
  tools?: MCPTool[];
  files?: AISkillFile[];
  source_type?: RegistryOption | null;
  uploadMode?: boolean;
  uploadedPackageName?: string;
}

export interface RegistryAssetFormProps {
  metadataOnly?: boolean;
  // 'agent' opens the form as an AI Application of type Agent.
  type?: RegistryAssetType | 'agent';
  asset?: RegistryAsset;
  onClose: () => void;
  onSaved: (type: RegistryAssetType, asset: RegistryAsset) => void;
}
