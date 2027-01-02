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
  Badge,
  Box,
  FormField,
  FormItemLabel,
  HintText,
  Tabs,
  Typography,
  useFieldDoc,
} from '@openmetadata/ui-core-components';
import { Change } from 'diff';
import { isEmpty } from 'lodash';
import {
  FC,
  ReactNode,
  useDeferredValue,
  useMemo,
  useRef,
  useState,
} from 'react';
import { Control, useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { TagLabel } from '../../generated/type/tagLabel';
import Assignees from '../../pages/TasksPage/shared/Assignees';
import { Option } from '../../pages/TasksPage/TasksPage.interface';
import { DescriptionDraftTarget } from '../../utils/ExtensionPointTypes';
import { getTagName } from '../../utils/TagsPureUtils';
import { fetchOptions } from '../../utils/TaskAssigneeUtils';
import ClassificationTagPicker from '../common/ClassificationTagPicker/ClassificationTagPicker';
import DescriptionDraftActions from '../common/DescriptionDraftActions/DescriptionDraftActions';
import RichTextEditor from '../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../common/RichTextEditor/RichTextEditor.interface';
import RichTextEditorPreviewerV1 from '../common/RichTextEditor/RichTextEditorPreviewerV1';
import {
  ChangeView,
  TagChange,
  TaskAssigneeDefaultSource,
  TaskRequestFormValues,
  TaskRequestKind,
  TaskRequestMode,
  TaskTargetValues,
} from './TaskRequestDrawer.interface';
import {
  getDescriptionChange,
  getDescriptionDiffParts,
  getTagChange,
  isEditableTaskTag,
  isTagChanged,
  TaskTargetSummary,
} from './TaskRequestDrawer.utils';

type BadgeColor = 'gray' | 'success' | 'error';

const EMPTY_TAGS: TagLabel[] = [];

const ASSIGNEE_DEFAULT_HINT_KEYS: Record<TaskAssigneeDefaultSource, string> = {
  [TaskAssigneeDefaultSource.Reviewers]:
    'message.task-assignees-default-reviewers',
  [TaskAssigneeDefaultSource.Owners]: 'message.task-assignees-default-owners',
  [TaskAssigneeDefaultSource.None]: 'message.task-assignees-no-default',
};

export const TaskTargetCard = ({ summary }: { summary: TaskTargetSummary }) => (
  <Box
    align="center"
    className="tw:rounded-xl tw:border tw:border-secondary tw:bg-secondary tw:p-3"
    data-testid="task-target-card"
    gap={3}>
    <span className="tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:bg-primary tw:text-secondary">
      {summary.icon}
    </span>
    <Box className="tw:min-w-0" direction="col">
      <Typography
        className="tw:uppercase tw:tracking-wide"
        color="secondary"
        size="text-xs"
        weight="semibold">
        {summary.kindLabel}
      </Typography>
      <Typography
        ellipsis
        data-testid="task-target-name"
        size="text-sm"
        weight="semibold">
        {summary.name}
      </Typography>
      {summary.path && (
        <Typography ellipsis color="secondary" size="text-xs">
          {summary.path}
        </Typography>
      )}
    </Box>
  </Box>
);

export const AssigneesField = ({
  control,
  defaultSource,
  entityLabel,
  initialOptions,
  currentUserId,
}: {
  control: Control<TaskRequestFormValues>;
  defaultSource: TaskAssigneeDefaultSource;
  entityLabel: string;
  initialOptions: Option[];
  currentUserId?: string;
}) => {
  const { t } = useTranslation();
  const [options, setOptions] = useState<Option[]>(initialOptions);
  const label = t('label.assignee-plural');
  const fieldDoc = useFieldDoc({
    name: 'assignees',
    label,
    doc: t('message.task-assignees-doc'),
  });

  const handleSearch = (query: string) =>
    fetchOptions({ query, setOptions, currentUserId, initialOptions });

  return (
    <FormField
      control={control}
      name="assignees"
      rules={{
        validate: (value) =>
          value.length > 0 ||
          t('message.field-text-is-required', { fieldText: label }),
      }}>
      {({ field, fieldState }) => (
        <Box data-testid="assignees" direction="col" gap={2} {...fieldDoc}>
          <Assignees
            isRequired
            hint={
              fieldState.error?.message
                ? undefined
                : t(ASSIGNEE_DEFAULT_HINT_KEYS[defaultSource], {
                    entity: entityLabel,
                  })
            }
            isInvalid={fieldState.invalid}
            label={label}
            options={options}
            value={field.value}
            onBlur={field.onBlur}
            onChange={field.onChange}
            onSearch={handleSearch}
          />
          {fieldState.error?.message && (
            <HintText isInvalid>{fieldState.error.message}</HintText>
          )}
        </Box>
      )}
    </FormField>
  );
};

const CurrentDescription = ({ description }: { description: string }) => {
  const { t } = useTranslation();

  return (
    <Box data-testid="current-description" direction="col" gap={2}>
      <FormItemLabel label={t('label.current-description')} />
      <Box
        className="tw:max-h-40 tw:overflow-y-auto tw:rounded-lg tw:border tw:border-secondary tw:bg-secondary tw:p-3"
        direction="col">
        <RichTextEditorPreviewerV1
          enableSeeMoreVariant={false}
          markdown={description}
        />
      </Box>
    </Box>
  );
};

const DIFF_PART_CLASS = {
  added:
    'tw:rounded-xs tw:bg-success-secondary tw:text-success-primary tw:no-underline',
  removed: 'tw:text-error-primary tw:line-through',
};

const DescriptionChanges = ({ parts }: { parts: Change[] }) => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:max-h-60 tw:overflow-y-auto tw:whitespace-pre-wrap tw:rounded-lg tw:border tw:border-secondary tw:p-3 tw:text-sm tw:text-primary"
      data-testid="description-changes">
      {parts.length === 0 && (
        <Typography color="secondary">
          {t('label.no-diff-available')}
        </Typography>
      )}
      {parts.map((part, index) => {
        const key = `${index}-${part.value}`;
        if (part.added) {
          return (
            <ins
              className={DIFF_PART_CLASS.added}
              data-testid="diff-added"
              key={key}>
              {part.value}
            </ins>
          );
        }
        if (part.removed) {
          return (
            <del
              className={DIFF_PART_CLASS.removed}
              data-testid="diff-removed"
              key={key}>
              {part.value}
            </del>
          );
        }

        return <span key={key}>{part.value}</span>;
      })}
    </div>
  );
};

const COUNT_BADGES = [
  { key: 'added', color: 'success', sign: '+' },
  { key: 'removed', color: 'error', sign: '−' },
] as const;

type ChangeCountKey = (typeof COUNT_BADGES)[number]['key'];

interface ChangeFieldProps {
  label: string;
  isUpdate: boolean;
  isInvalid: boolean;
  fieldDoc: ReturnType<typeof useFieldDoc>;
  counts: Record<ChangeCountKey, number>;
  countLabelKeys: Record<ChangeCountKey, string>;
  testIds: Record<'field' | 'editTab' | 'changesTab' | ChangeCountKey, string>;
  editor: ReactNode;
  changes: ReactNode;
  footer: ReactNode;
  action?: ReactNode;
}

const ChangeField = ({
  label,
  isUpdate,
  isInvalid,
  fieldDoc,
  counts,
  countLabelKeys,
  testIds,
  editor,
  changes,
  footer,
  action,
}: ChangeFieldProps) => {
  const { t } = useTranslation();
  const [view, setView] = useState(ChangeView.Edit);
  const fieldProps = {
    'aria-invalid': isInvalid || undefined,
    'data-testid': testIds.field,
    direction: 'col',
    gap: 2,
    ...fieldDoc,
  } as const;

  if (!isUpdate) {
    return (
      <Box {...fieldProps}>
        <Box align="center" gap={2} justify="between">
          <Box align="center" gap={1}>
            <FormItemLabel label={label} />
            <Typography color="secondary" size="text-sm">
              {`(${t('label.optional')})`}
            </Typography>
          </Box>
          {action}
        </Box>
        {editor}
        {footer}
      </Box>
    );
  }

  return (
    <Tabs
      selectedKey={view}
      onSelectionChange={(key) => setView(key as ChangeView)}>
      <Box {...fieldProps}>
        <Box align="center" gap={2} justify="between">
          <Box align="center" gap={2}>
            <FormItemLabel required label={label} />
            {COUNT_BADGES.map(
              ({ key, color, sign }) =>
                counts[key] > 0 && (
                  <Badge
                    aria-label={t(countLabelKeys[key], {
                      number: counts[key],
                    })}
                    color={color}
                    data-testid={testIds[key]}
                    key={key}
                    size="sm">
                    {`${sign}${counts[key]}`}
                  </Badge>
                )
            )}
          </Box>
          <Box align="center" gap={2}>
            {action}
            <Tabs.List aria-label={label} size="sm" type="button-border">
              <Tabs.Item
                data-testid={testIds.editTab}
                id={ChangeView.Edit}
                label={t('label.edit')}
              />
              <Tabs.Item
                data-testid={testIds.changesTab}
                id={ChangeView.Changes}
                label={t('label.change-plural')}
              />
            </Tabs.List>
          </Box>
        </Box>
        <Tabs.Panel
          shouldForceMount
          className="tw:data-inert:hidden"
          id={ChangeView.Edit}>
          {editor}
        </Tabs.Panel>
        <Tabs.Panel id={ChangeView.Changes}>{changes}</Tabs.Panel>
        {footer}
      </Box>
    </Tabs>
  );
};

const FieldFooter = ({
  error,
  hintKey,
}: {
  error?: string;
  hintKey?: string;
}) => {
  const { t } = useTranslation();

  if (error) {
    return <HintText isInvalid>{error}</HintText>;
  }

  return hintKey ? <HintText>{t(hintKey)}</HintText> : null;
};

const getDescriptionUpdateHint = (
  isChanged: boolean,
  isFormatOnly: boolean
) => {
  if (isFormatOnly) {
    return 'message.task-description-format-only';
  }

  return isChanged ? undefined : 'message.task-update-description-hint';
};

const DESCRIPTION_TEST_IDS = {
  field: 'description-field',
  editTab: 'description-edit-tab',
  changesTab: 'description-changes-tab',
  added: 'words-added',
  removed: 'words-removed',
};

const DESCRIPTION_COUNT_LABEL_KEYS = {
  added: 'message.task-description-words-added',
  removed: 'message.task-description-words-removed',
};

const DescriptionField = ({
  control,
  mode,
  currentDescription,
  draftTarget,
}: {
  control: Control<TaskRequestFormValues>;
  mode: TaskRequestMode;
  currentDescription: string;
  draftTarget: DescriptionDraftTarget;
}) => {
  const { t } = useTranslation();
  const editorRef = useRef<EditorContentRef>(null);
  const isUpdate = mode === TaskRequestMode.Update;
  const label = isUpdate
    ? t('label.new-description')
    : t('label.suggested-description');
  const fieldDoc = useFieldDoc({
    name: 'newDescription',
    label,
    doc: t('message.task-description-doc'),
  });
  const newDescription = useDeferredValue(
    useWatch({ control, name: 'newDescription' })
  );
  const parts = useMemo(
    () =>
      isUpdate
        ? getDescriptionDiffParts(currentDescription, newDescription)
        : [],
    [isUpdate, currentDescription, newDescription]
  );
  const change = useMemo(
    () => getDescriptionChange(currentDescription, newDescription, parts),
    [currentDescription, newDescription, parts]
  );
  const hintKey = isUpdate
    ? getDescriptionUpdateHint(change.isChanged, change.isFormatOnly)
    : 'message.task-request-description-hint';

  return (
    <FormField
      control={control}
      name="newDescription"
      rules={{
        validate: (value) =>
          !isUpdate ||
          getDescriptionChange(
            currentDescription,
            value,
            getDescriptionDiffParts(currentDescription, value)
          ).isChanged ||
          t('message.task-description-unchanged-error'),
      }}>
      {({ field, fieldState }) => (
        <ChangeField
          action={
            <DescriptionDraftActions
              currentDescription={currentDescription}
              target={draftTarget}
              onDraft={(markdown) => {
                editorRef.current?.setEditorContent(markdown);
                field.onChange(
                  editorRef.current?.getEditorContent() ?? markdown
                );
              }}
            />
          }
          changes={<DescriptionChanges parts={parts} />}
          countLabelKeys={DESCRIPTION_COUNT_LABEL_KEYS}
          counts={change}
          editor={
            <RichTextEditor
              aria-label={label}
              className="new-form-style"
              initialValue={field.value}
              placeHolder={t('message.enter-a-description')}
              ref={editorRef}
              onTextChange={field.onChange}
            />
          }
          fieldDoc={fieldDoc}
          footer={
            <FieldFooter error={fieldState.error?.message} hintKey={hintKey} />
          }
          isInvalid={fieldState.invalid}
          isUpdate={isUpdate}
          label={label}
          testIds={DESCRIPTION_TEST_IDS}
        />
      )}
    </FormField>
  );
};

const TagBadge = ({
  tag,
  color,
  isRemoved = false,
}: {
  tag: TagLabel;
  color: BadgeColor;
  isRemoved?: boolean;
}) => (
  <Badge
    className={isRemoved ? 'tw:line-through' : undefined}
    color={color}
    data-testid={`tag-${tag.tagFQN}`}
    size="sm"
    tooltip={tag.tagFQN}>
    {getTagName(tag)}
  </Badge>
);

const TagList = ({
  tags,
  color,
  isRemoved,
  testId,
}: {
  tags: TagLabel[];
  color: BadgeColor;
  isRemoved?: boolean;
  testId: string;
}) => (
  <Box data-testid={testId} gap={2} wrap="wrap">
    {tags.map((tag) => (
      <TagBadge
        color={color}
        isRemoved={isRemoved}
        key={tag.tagFQN}
        tag={tag}
      />
    ))}
  </Box>
);

const CurrentTags = ({ tags }: { tags: TagLabel[] }) => {
  const { t } = useTranslation();

  return (
    <Box data-testid="current-tags" direction="col" gap={2}>
      <FormItemLabel label={t('label.current-tag-plural')} />
      {isEmpty(tags) ? (
        <Typography color="secondary" size="text-sm">
          {t('label.no-tags-added')}
        </Typography>
      ) : (
        <TagList color="gray" tags={tags} testId="current-tag-list" />
      )}
    </Box>
  );
};

const TagChanges = ({ change }: { change: TagChange }) => {
  const { t } = useTranslation();

  return (
    <Box
      className="tw:rounded-lg tw:border tw:border-secondary tw:p-3"
      data-testid="tags-changes"
      direction="col"
      gap={2}>
      {!isEmpty(change.added) && (
        <TagList color="success" tags={change.added} testId="tags-diff-added" />
      )}
      {!isEmpty(change.removed) && (
        <TagList
          isRemoved
          color="error"
          tags={change.removed}
          testId="tags-diff-removed"
        />
      )}
      {!isTagChanged(change) && (
        <Typography color="secondary">
          {t('label.no-diff-available')}
        </Typography>
      )}
    </Box>
  );
};

const TAGS_TEST_IDS = {
  field: 'tags-field',
  editTab: 'tags-edit-tab',
  changesTab: 'tags-changes-tab',
  added: 'tags-added',
  removed: 'tags-removed',
};

const TAGS_COUNT_LABEL_KEYS = {
  added: 'message.task-tags-added',
  removed: 'message.task-tags-removed',
};

const getTagsHint = (isUpdate: boolean, isChanged: boolean) => {
  if (!isUpdate) {
    return 'message.task-request-tags-hint';
  }

  return isChanged ? undefined : 'message.task-update-tags-hint';
};

const TagsField = ({
  control,
  mode,
  currentTags,
}: {
  control: Control<TaskRequestFormValues>;
  mode: TaskRequestMode;
  currentTags: TagLabel[];
}) => {
  const { t } = useTranslation();
  const isUpdate = mode === TaskRequestMode.Update;
  const label = isUpdate
    ? t('label.new-tag-plural')
    : t('label.suggested-tag-plural');
  const fieldDoc = useFieldDoc({
    name: 'tags',
    label,
    doc: t('message.task-tags-doc'),
  });
  const baseTags = isUpdate ? currentTags : EMPTY_TAGS;
  const tags = useWatch({ control, name: 'tags' });
  const change = useMemo(() => getTagChange(baseTags, tags), [baseTags, tags]);
  const counts = { added: change.added.length, removed: change.removed.length };

  return (
    <FormField
      control={control}
      name="tags"
      rules={{
        validate: (value) =>
          !isUpdate ||
          isTagChanged(getTagChange(currentTags, value)) ||
          t('message.task-tags-unchanged-error'),
      }}>
      {({ field, fieldState }) => (
        <ChangeField
          changes={<TagChanges change={change} />}
          countLabelKeys={TAGS_COUNT_LABEL_KEYS}
          counts={counts}
          editor={
            <ClassificationTagPicker
              data-testid="task-tags-picker"
              placeholder={label}
              value={field.value.filter(isEditableTaskTag)}
              onChange={(picked) =>
                field.onChange([
                  ...field.value.filter((tag) => !isEditableTaskTag(tag)),
                  ...picked,
                ])
              }
            />
          }
          fieldDoc={fieldDoc}
          footer={
            <FieldFooter
              error={fieldState.error?.message}
              hintKey={getTagsHint(isUpdate, isTagChanged(change))}
            />
          }
          isInvalid={fieldState.invalid}
          isUpdate={isUpdate}
          label={label}
          testIds={TAGS_TEST_IDS}
        />
      )}
    </FormField>
  );
};

interface TargetFieldsProps {
  control: Control<TaskRequestFormValues>;
  mode: TaskRequestMode;
  current: TaskTargetValues;
  draftTarget: DescriptionDraftTarget;
}

const DescriptionTargetFields = ({
  control,
  mode,
  current,
  draftTarget,
}: TargetFieldsProps) => (
  <>
    {mode === TaskRequestMode.Update && (
      <CurrentDescription description={current.description} />
    )}
    <DescriptionField
      control={control}
      currentDescription={current.description}
      draftTarget={draftTarget}
      mode={mode}
    />
  </>
);

const TagsTargetFields = ({
  control,
  mode,
  current,
}: Omit<TargetFieldsProps, 'draftTarget'>) => (
  <>
    {mode === TaskRequestMode.Update && <CurrentTags tags={current.tags} />}
    <TagsField control={control} currentTags={current.tags} mode={mode} />
  </>
);

export const TARGET_FIELDS: Record<TaskRequestKind, FC<TargetFieldsProps>> = {
  [TaskRequestKind.Description]: DescriptionTargetFields,
  [TaskRequestKind.Tags]: TagsTargetFields,
};

export const TaskPreview = ({ taskName }: { taskName: string }) => {
  const { t } = useTranslation();

  return (
    <Box
      className="tw:rounded-lg tw:border tw:border-dashed tw:border-secondary tw:p-3"
      data-testid="task-preview"
      direction="col"
      gap={1}>
      <Typography color="secondary" size="text-xs">
        {t('message.task-creates-inbox-task')}
      </Typography>
      <Typography
        data-testid="task-preview-name"
        size="text-sm"
        weight="medium">
        {taskName}
      </Typography>
    </Box>
  );
};
