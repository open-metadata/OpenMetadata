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
  Box,
  Button,
  Card,
  HookForm,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import type { ReactNode } from 'react';
import type { FieldValues, UseFormReturn } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { useUnsavedChangesPrompt } from '../../../../../../hooks/discovery/personal-space/useUnsavedChangesPrompt';
import UnsavedChangesPrompt from '../../components/UnsavedChangesPrompt';

interface SettingsFormSectionProps {
  /** Omit when the page header already names the form. */
  title?: string;
  children: ReactNode;
}

/** Uppercase caption above a bordered card laying its fields out in two columns. */
export const SettingsFormSection = ({
  title,
  children,
}: SettingsFormSectionProps) => (
  <Box direction="col" gap={3}>
    {title && (
      <Typography
        className="tw:px-1 tw:text-primary tw:uppercase"
        size="text-xs"
        weight="medium">
        {title}
      </Typography>
    )}
    <Card variant="muted">
      <Card.Content className="tw:grid tw:grid-cols-1 tw:gap-x-8 tw:gap-y-5 tw:md:grid-cols-2">
        {children}
      </Card.Content>
    </Card>
  </Box>
);

interface SettingsFormLayoutProps<T extends FieldValues> {
  form: UseFormReturn<T>;
  testId: string;
  showHint: boolean;
  isSaving: boolean;
  isSaveDisabled?: boolean;
  onCancel: () => void;
  onSubmit: (values: T) => void | Promise<void>;
  children: ReactNode;
  /** Center the form column horizontally. */
  centered?: boolean;
  /** Classic settings page: the page owns the gutters and scroll, so actions follow the form. */
  isPage?: boolean;
}

const SettingsFormLayout = <T extends FieldValues>({
  form,
  testId,
  showHint,
  isSaving,
  isSaveDisabled = false,
  onCancel,
  onSubmit,
  children,
  centered,
  isPage = false,
}: SettingsFormLayoutProps<T>) => {
  const { t } = useTranslation();
  // Settings saves report failure only through a toast, so the prompt offers
  // Discard or Continue editing rather than a "Save & go" that could leave
  // after a failed save.
  const { runGuarded, promptProps } = useUnsavedChangesPrompt(
    form.formState.isDirty
  );

  return (
    <HookForm
      className={classNames('tw:flex tw:flex-col', {
        'tw:h-full tw:min-h-0': !isPage,
      })}
      data-testid={testId}
      fieldDocDisplay="popover"
      fieldDocVariant="muted"
      form={form}
      renderFieldDoc={(text) => (
        <Typography className="tw:text-tertiary" size="text-sm">
          {text}
        </Typography>
      )}
      showFieldDocs={showHint}
      onSubmit={form.handleSubmit(onSubmit)}>
      <div
        className={classNames({
          'tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:p-8 tw:pt-0': !isPage,
        })}>
        <Box
          className={classNames({
            'tw:max-w-240': !isPage,
            'tw:w-full tw:mx-auto': centered,
          })}
          direction="col"
          gap={8}>
          {children}
        </Box>
      </div>
      <Box
        className={classNames('tw:shrink-0 tw:py-4', {
          'tw:border-t tw:border-secondary tw:bg-surface tw:px-8': !isPage,
        })}
        direction="row"
        gap={3}
        justify="end">
        <Button
          color="tertiary"
          data-testid="cancel-button"
          isDisabled={isSaving}
          onPress={() => runGuarded(onCancel)}>
          {t('label.cancel')}
        </Button>
        <Button
          color="primary"
          data-testid="save-button"
          isDisabled={isSaveDisabled}
          isLoading={isSaving}
          type="submit">
          {t('label.save')}
        </Button>
      </Box>
      <UnsavedChangesPrompt {...promptProps} />
    </HookForm>
  );
};

export default SettingsFormLayout;

export const SettingsSkeleton = ({
  rows = 4,
  variant = 'muted',
}: {
  rows?: number;
  /** `default` when rendered inside another muted container. */
  variant?: 'default' | 'muted';
}) => (
  <Card data-testid="settings-skeleton" variant={variant}>
    <Card.Content>
      <Box direction="col" gap={4}>
        {Array.from({ length: rows }, (_, index) => (
          <Skeleton height={20} key={index} variant="rounded" width="100%" />
        ))}
      </Box>
    </Card.Content>
  </Card>
);
