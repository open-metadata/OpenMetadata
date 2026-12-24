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
import { Change, diffWords } from 'diff';
import { isEmpty, isString, sumBy } from 'lodash';
import { ReactNode } from 'react';
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import { EntityField } from '../../constants/Feeds.constants';
import { EntityType } from '../../enums/entity.enum';
import { Glossary } from '../../generated/entity/data/glossary';
import { EntityData, Option } from '../../pages/TasksPage/TasksPage.interface';
import { JsonSchemaObject } from '../../rest/taskFormSchemasAPI';
import { getReadableText } from '../../utils/BlockEditorPureUtils';
import { getEntityIcon } from '../../utils/EntityIconUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import { t } from '../../utils/i18next/LocalUtil';
import { getBreadCrumbList } from '../../utils/TaskEntityFetchUtils';
import { getTaskFieldNames } from '../../utils/TaskFieldPathUtils';
import {
  getColumnObjectByPath,
  getTaskAssignee,
  getTaskFieldColumns,
} from '../../utils/TaskFieldUtils';
import {
  EditablePayloadConfig,
  getEditablePayloadConfig,
} from '../../utils/TaskFormSchemaUtils';
import {
  DescriptionChange,
  TaskAssigneeDefaultSource,
  TaskRequestTarget,
} from './TaskRequestDrawer.interface';

const TARGET_PATH_SEPARATOR = ' · ';
const HIDDEN_WIDGET = 'hidden';

const DEFAULT_DESCRIPTION_PAYLOAD_FIELDS: Required<
  Pick<
    EditablePayloadConfig,
    'fieldPathField' | 'currentValueField' | 'editedValueField'
  >
> = {
  fieldPathField: 'fieldPath',
  currentValueField: 'currentDescription',
  editedValueField: 'newDescription',
};

export interface TaskTargetSummary {
  name: string;
  path: string;
  kindLabel: string;
  icon: ReactNode;
}

const getTargetFieldNames = (target: TaskRequestTarget) =>
  target.field ? getTaskFieldNames(target.value) : [];

const getFieldKindLabel = (field: string) =>
  field.endsWith(EntityField.COLUMNS) ? t('label.column') : t('label.field');

export const getTaskTargetSummary = (
  target: TaskRequestTarget,
  entityData: EntityData
): TaskTargetSummary => {
  const fieldNames = getTargetFieldNames(target);
  const isField = !isEmpty(fieldNames);
  const crumbs = getBreadCrumbList(entityData, target.entityType).map(
    (crumb) => crumb.name
  );

  return {
    name: isField
      ? fieldNames.join(FQN_SEPARATOR_CHAR)
      : getEntityName(entityData),
    path: (isField ? crumbs : crumbs.slice(0, -1)).join(TARGET_PATH_SEPARATOR),
    kindLabel: isField
      ? getFieldKindLabel(target.field ?? '')
      : entityUtilClassBase.getFormattedEntityType(target.entityType),
    icon: getEntityIcon(isField ? EntityType.TABLE_COLUMN : target.entityType),
  };
};

export const getTargetDescription = (
  target: TaskRequestTarget,
  entityData: EntityData
): string => {
  const fieldNames = getTargetFieldNames(target);

  if (isEmpty(fieldNames)) {
    return entityData.description ?? '';
  }

  return (
    getColumnObjectByPath(
      fieldNames,
      getTaskFieldColumns(target.entityType, entityData, target.field),
      target.entityType
    ).description ?? ''
  );
};

export const getDefaultTaskAssignees = (
  entityData: EntityData,
  currentUserId?: string
): { source: TaskAssigneeDefaultSource; assignees: Option[] } => {
  const { reviewers, owners } = entityData as Glossary;
  let source = TaskAssigneeDefaultSource.None;

  if (!isEmpty(reviewers)) {
    source = TaskAssigneeDefaultSource.Reviewers;
  } else if (!isEmpty(owners)) {
    source = TaskAssigneeDefaultSource.Owners;
  }

  return {
    source,
    assignees: getTaskAssignee(entityData as Glossary).filter(
      (assignee) => assignee.value !== currentUserId
    ),
  };
};

export const getDescriptionPayloadFields = (uiSchema?: JsonSchemaObject) => ({
  ...DEFAULT_DESCRIPTION_PAYLOAD_FIELDS,
  ...getEditablePayloadConfig(uiSchema),
});

export const hideDescriptionPayloadFields = (
  uiSchema?: JsonSchemaObject
): JsonSchemaObject => {
  const { fieldPathField, currentValueField, editedValueField } =
    getDescriptionPayloadFields(uiSchema);

  return [fieldPathField, currentValueField, editedValueField]
    .filter(isString)
    .reduce<JsonSchemaObject>(
      (acc, fieldName) => ({
        ...acc,
        [fieldName]: {
          ...(acc[fieldName] as JsonSchemaObject | undefined),
          'ui:widget': HIDDEN_WIDGET,
        },
      }),
      uiSchema ?? {}
    );
};

const countWords = (text: string) => text.split(/\s+/).filter(Boolean).length;

const normalizeMarkup = (markup: string) => markup.replace(/\s+/g, ' ').trim();

export const getDescriptionDiffParts = (
  current: string,
  proposed: string
): Change[] => diffWords(getReadableText(current), getReadableText(proposed));

export const getDescriptionChange = (
  current: string,
  proposed: string,
  parts: Change[]
): DescriptionChange => {
  const added = sumBy(
    parts.filter((part) => part.added),
    (part) => countWords(part.value)
  );
  const removed = sumBy(
    parts.filter((part) => part.removed),
    (part) => countWords(part.value)
  );
  const isTextChanged = added > 0 || removed > 0;
  const isMarkupChanged =
    normalizeMarkup(current) !== normalizeMarkup(proposed);

  return {
    added,
    removed,
    isChanged: isTextChanged || isMarkupChanged,
    isFormatOnly: !isTextChanged && isMarkupChanged,
  };
};

export const hasVisiblePayloadFields = (
  schema?: JsonSchemaObject,
  uiSchema?: JsonSchemaObject
) =>
  Object.keys((schema?.properties as JsonSchemaObject | undefined) ?? {}).some(
    (fieldName) =>
      (uiSchema?.[fieldName] as JsonSchemaObject | undefined)?.['ui:widget'] !==
      HIDDEN_WIDGET
  );
