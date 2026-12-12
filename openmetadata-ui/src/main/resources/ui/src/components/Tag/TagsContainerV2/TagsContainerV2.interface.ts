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

import { EntityTags } from 'Models';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { DisplayType, LayoutType } from '../TagsViewer/TagsViewer.interface';

export interface TagsContainerV2Props {
  permission: boolean;
  /**
   * Show the request-tags and conversation buttons. When left out, they follow
   * `permission`; when set, they show even for users who cannot edit tags.
   */
  showTaskHandler?: boolean;
  selectedTags: EntityTags[];
  entityType?: string;
  entityFqn?: string;
  tagType: TagSource;
  columnData?: {
    fqn: string;
    name?: string;
  };
  showBottomEditButton?: boolean;
  showInlineEditButton?: boolean;
  children?: React.ReactNode;
  displayType?: DisplayType;
  layoutType?: LayoutType;
  onSelectionChange?: (selectedTags: EntityTags[]) => Promise<void>;
  defaultState?: State;
  defaultLabelType?: LabelType;
  sizeCap?: number;
  newLook?: boolean;
  // Props to control the dropdown state from the Generic Provider
  useGenericControls?: boolean;
  multiSelect?: boolean;
}
