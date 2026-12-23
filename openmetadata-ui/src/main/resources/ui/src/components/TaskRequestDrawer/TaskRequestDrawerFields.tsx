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
import { useDeferredValue, useMemo, useState } from 'react';
import { Control, useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import Assignees from '../../pages/TasksPage/shared/Assignees';
import { Option } from '../../pages/TasksPage/TasksPage.interface';
import { fetchOptions } from '../../utils/TaskAssigneeUtils';
import RichTextEditor from '../common/RichTextEditor/RichTextEditor';
import RichTextEditorPreviewerV1 from '../common/RichTextEditor/RichTextEditorPreviewerV1';
import {
  DescriptionView,
  TaskAssigneeDefaultSource,
  TaskRequestFormValues,
  TaskRequestMode,
} from './TaskRequestDrawer.interface';
import {
  getDescriptionChange,
  getDescriptionDiffParts,
  TaskTargetSummary,
} from './TaskRequestDrawer.utils';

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

export const CurrentDescription = ({
  description,
}: {
  description: string;
}) => {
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

const getUpdateHint = (isChanged: boolean, isFormatOnly: boolean) => {
  if (isFormatOnly) {
    return 'message.task-description-format-only';
  }

  return isChanged ? undefined : 'message.task-update-description-hint';
};

export const DescriptionField = ({
  control,
  mode,
  currentDescription,
}: {
  control: Control<TaskRequestFormValues>;
  mode: TaskRequestMode;
  currentDescription: string;
}) => {
  const { t } = useTranslation();
  const [view, setView] = useState(DescriptionView.Edit);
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
    ? getUpdateHint(change.isChanged, change.isFormatOnly)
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
      {({ field, fieldState }) => {
        const editor = (
          <RichTextEditor
            aria-label={label}
            className="new-form-style"
            initialValue={field.value}
            placeHolder={t('message.enter-a-description')}
            onTextChange={field.onChange}
          />
        );
        const footer = fieldState.error?.message ? (
          <HintText isInvalid>{fieldState.error.message}</HintText>
        ) : (
          hintKey && <HintText>{t(hintKey)}</HintText>
        );

        if (!isUpdate) {
          return (
            <Box
              aria-invalid={fieldState.invalid || undefined}
              data-testid="description-field"
              direction="col"
              gap={2}
              {...fieldDoc}>
              <Box align="center" gap={1}>
                <FormItemLabel label={label} />
                <Typography color="secondary" size="text-sm">
                  {`(${t('label.optional')})`}
                </Typography>
              </Box>
              {editor}
              {footer}
            </Box>
          );
        }

        return (
          <Tabs
            selectedKey={view}
            onSelectionChange={(key) => setView(key as DescriptionView)}>
            <Box
              aria-invalid={fieldState.invalid || undefined}
              data-testid="description-field"
              direction="col"
              gap={2}
              {...fieldDoc}>
              <Box align="center" gap={2} justify="between">
                <Box align="center" gap={2}>
                  <FormItemLabel required label={label} />
                  {change.added > 0 && (
                    <Badge
                      aria-label={t('message.task-description-words-added', {
                        number: change.added,
                      })}
                      color="success"
                      data-testid="words-added"
                      size="sm">
                      {`+${change.added}`}
                    </Badge>
                  )}
                  {change.removed > 0 && (
                    <Badge
                      aria-label={t('message.task-description-words-removed', {
                        number: change.removed,
                      })}
                      color="error"
                      data-testid="words-removed"
                      size="sm">
                      {`−${change.removed}`}
                    </Badge>
                  )}
                </Box>
                <Tabs.List aria-label={label} size="sm" type="button-border">
                  <Tabs.Item
                    data-testid="description-edit-tab"
                    id={DescriptionView.Edit}
                    label={t('label.edit')}
                  />
                  <Tabs.Item
                    data-testid="description-changes-tab"
                    id={DescriptionView.Changes}
                    label={t('label.change-plural')}
                  />
                </Tabs.List>
              </Box>
              <Tabs.Panel
                shouldForceMount
                className="tw:data-inert:hidden"
                id={DescriptionView.Edit}>
                {editor}
              </Tabs.Panel>
              <Tabs.Panel id={DescriptionView.Changes}>
                <DescriptionChanges parts={parts} />
              </Tabs.Panel>
              {footer}
            </Box>
          </Tabs>
        );
      }}
    </FormField>
  );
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
