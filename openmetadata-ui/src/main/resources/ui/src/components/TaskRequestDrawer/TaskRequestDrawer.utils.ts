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
import { Chart } from '../../generated/entity/data/chart';
import { Glossary } from '../../generated/entity/data/glossary';
import { TagLabel, TagSource } from '../../generated/type/tagLabel';
import { EntityData, Option } from '../../pages/TasksPage/TasksPage.interface';
import { JsonSchemaObject } from '../../rest/taskFormSchemasAPI';
import { TaskPayload } from '../../rest/tasksAPI';
import {
  getReadableText,
  isDescriptionContentEmpty,
} from '../../utils/BlockEditorPureUtils';
import { getEntityIcon } from '../../utils/EntityIconUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';
import { t } from '../../utils/i18next/LocalUtil';
import { isCertificationTag, isTierTag } from '../../utils/TablePureUtils';
import { getBreadCrumbList } from '../../utils/TaskEntityFetchUtils';
import {
  buildTaskFieldPath,
  getTaskFieldNames,
} from '../../utils/TaskFieldPathUtils';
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
  TagChange,
  TaskAssigneeDefaultSource,
  TaskRequestFormValues,
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
  TaskTargetValues,
} from './TaskRequestDrawer.interface';

const TARGET_PATH_SEPARATOR = ' · ';
const HIDDEN_WIDGET = 'hidden';

type PayloadFieldNames<K extends keyof EditablePayloadConfig> = Required<
  Pick<EditablePayloadConfig, K>
>;

type DescriptionPayloadFields = PayloadFieldNames<
  'fieldPathField' | 'currentValueField' | 'editedValueField'
>;

type TagPayloadFields = PayloadFieldNames<
  'fieldPathField' | 'currentTagsField' | 'addTagsField' | 'removeTagsField'
>;

const DEFAULT_DESCRIPTION_PAYLOAD_FIELDS: DescriptionPayloadFields = {
  fieldPathField: 'fieldPath',
  currentValueField: 'currentDescription',
  editedValueField: 'newDescription',
};

const DEFAULT_TAG_PAYLOAD_FIELDS: TagPayloadFields = {
  fieldPathField: 'fieldPath',
  currentTagsField: 'currentTags',
  addTagsField: 'tagsToAdd',
  removeTagsField: 'tagsToRemove',
};

const DEFAULT_PAYLOAD_FIELDS: Record<
  TaskRequestKind,
  DescriptionPayloadFields | TagPayloadFields
> = {
  [TaskRequestKind.Description]: DEFAULT_DESCRIPTION_PAYLOAD_FIELDS,
  [TaskRequestKind.Tags]: DEFAULT_TAG_PAYLOAD_FIELDS,
};

const TAG_OPERATION: Record<TaskRequestMode, string> = {
  [TaskRequestMode.Request]: 'Add',
  [TaskRequestMode.Update]: 'Replace',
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

export const getTargetValues = (
  target: TaskRequestTarget,
  entityData: EntityData,
  chartData?: Chart[]
): TaskTargetValues => {
  const fieldNames = getTargetFieldNames(target);
  const isField = !isEmpty(fieldNames);
  const values = isField
    ? getColumnObjectByPath(
        fieldNames,
        getTaskFieldColumns(target.entityType, entityData, target.field),
        target.entityType,
        chartData
      )
    : entityData;

  return {
    description: values.description ?? '',
    tags: values.tags ?? [],
    fieldFqn: isField ? values.fullyQualifiedName : undefined,
  };
};

/** A dashboard chart's tags come from the chart, fetched after the dashboard. */
export const needsChartData = ({
  kind,
  entityType,
  field,
}: TaskRequestTarget) =>
  kind === TaskRequestKind.Tags &&
  Boolean(field) &&
  entityType === EntityType.DASHBOARD;

export const getInitialFormValues = (
  mode: TaskRequestMode,
  current: TaskTargetValues,
  assignees: Option[]
): TaskRequestFormValues =>
  mode === TaskRequestMode.Update
    ? { assignees, newDescription: current.description, tags: current.tags }
    : { assignees, newDescription: '', tags: [] };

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

const getDescriptionPayloadFields = (
  uiSchema?: JsonSchemaObject
): DescriptionPayloadFields => ({
  ...DEFAULT_DESCRIPTION_PAYLOAD_FIELDS,
  ...getEditablePayloadConfig(uiSchema),
});

const getTagPayloadFields = (
  uiSchema?: JsonSchemaObject
): TagPayloadFields => ({
  ...DEFAULT_TAG_PAYLOAD_FIELDS,
  ...getEditablePayloadConfig(uiSchema),
});

export const hideTaskPayloadFields = (
  kind: TaskRequestKind,
  uiSchema?: JsonSchemaObject
): JsonSchemaObject => {
  const editableFields = Object.keys(DEFAULT_PAYLOAD_FIELDS[kind]) as Array<
    keyof EditablePayloadConfig
  >;
  const fieldNames = {
    ...DEFAULT_PAYLOAD_FIELDS[kind],
    ...getEditablePayloadConfig(uiSchema),
  };

  return editableFields
    .map((key) => fieldNames[key])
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

/** Tier and certification have their own controls, and glossary terms their own picker. */
export const isEditableTaskTag = (tag: TagLabel) =>
  tag.source === TagSource.Classification &&
  !isTierTag(tag.tagFQN) &&
  !isCertificationTag(tag.tagFQN);

export const getTagChange = (
  current: TagLabel[],
  proposed: TagLabel[]
): TagChange => {
  const currentFqns = new Set(current.map((tag) => tag.tagFQN));
  const proposedFqns = new Set(proposed.map((tag) => tag.tagFQN));

  return {
    added: proposed.filter((tag) => !currentFqns.has(tag.tagFQN)),
    removed: current.filter((tag) => !proposedFqns.has(tag.tagFQN)),
  };
};

export const isTagChanged = ({ added, removed }: TagChange) =>
  !isEmpty(added) || !isEmpty(removed);

interface TaskPayloadInput {
  target: TaskRequestTarget;
  current: TaskTargetValues;
  proposed: Pick<TaskTargetValues, 'tags'> & { newDescription: string };
  uiSchema?: JsonSchemaObject;
}

const buildDescriptionPayload = ({
  target,
  current,
  proposed,
  uiSchema,
}: TaskPayloadInput): TaskPayload => {
  const fields = getDescriptionPayloadFields(uiSchema);

  return {
    [fields.fieldPathField]: buildTaskFieldPath(
      target.field,
      target.value,
      'description'
    ),
    [fields.currentValueField]: current.description,
    [fields.editedValueField]: isDescriptionContentEmpty(
      proposed.newDescription
    )
      ? ''
      : proposed.newDescription,
  };
};

/**
 * A request starts from no tags and adds the suggestions. An update proposes
 * the field's whole tag set, so it carries every current tag and what changed.
 */
const buildTagPayload = ({
  target,
  current,
  proposed,
  uiSchema,
}: TaskPayloadInput): TaskPayload => {
  const fields = getTagPayloadFields(uiSchema);
  const currentTags =
    target.mode === TaskRequestMode.Update ? current.tags : [];
  const { added, removed } = getTagChange(currentTags, proposed.tags);

  return {
    [fields.fieldPathField]: buildTaskFieldPath(
      target.field,
      target.value,
      'tags'
    ),
    [fields.currentTagsField]: currentTags,
    [fields.addTagsField]: added,
    [fields.removeTagsField]: removed,
    operation: TAG_OPERATION[target.mode],
  };
};

const TASK_PAYLOAD_BUILDERS: Record<
  TaskRequestKind,
  (input: TaskPayloadInput) => TaskPayload
> = {
  [TaskRequestKind.Description]: buildDescriptionPayload,
  [TaskRequestKind.Tags]: buildTagPayload,
};

export const buildTaskRequestPayload = (input: TaskPayloadInput) =>
  TASK_PAYLOAD_BUILDERS[input.target.kind](input);
