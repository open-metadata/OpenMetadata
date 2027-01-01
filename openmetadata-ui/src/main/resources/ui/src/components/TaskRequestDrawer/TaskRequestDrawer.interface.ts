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
import { EntityType } from '../../enums/entity.enum';
import { TagLabel } from '../../generated/type/tagLabel';
import { Option } from '../../pages/TasksPage/TasksPage.interface';

export enum TaskRequestKind {
  Description = 'description',
  Tags = 'tags',
}

export enum TaskRequestMode {
  Request = 'request',
  Update = 'update',
}

export enum TaskAssigneeDefaultSource {
  Reviewers = 'reviewers',
  Owners = 'owners',
  None = 'none',
}

export enum ChangeView {
  Edit = 'edit',
  Changes = 'changes',
}

export interface TaskRequestTarget {
  kind: TaskRequestKind;
  mode: TaskRequestMode;
  entityType: EntityType;
  entityFqn: string;
  field?: string;
  value?: string;
}

export interface TaskRequestDrawerProps {
  target: TaskRequestTarget;
  open: boolean;
  onClose: () => void;
}

export interface TaskRequestFormValues {
  assignees: Option[];
  newDescription: string;
  tags: TagLabel[];
}

export interface DescriptionChange {
  added: number;
  removed: number;
  isChanged: boolean;
  isFormatOnly: boolean;
}

export interface TagChange {
  added: TagLabel[];
  removed: TagLabel[];
}

export interface TaskTargetValues {
  description: string;
  tags: TagLabel[];
  fieldFqn?: string;
}
