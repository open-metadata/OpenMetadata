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
  FileTrigger,
  RadioButton,
  RadioGroup,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Edit01,
  File02,
  GitBranch01,
} from '@openmetadata/ui-core-components/icons';
import { useEffect, useRef, useState } from 'react';
import { DropZone } from 'react-aria-components';
import type { UseFormReturn } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import RegistryAssetField from './RegistryAssetField';
import { SKILL_GIT_FIELDS } from './RegistryAssetForm.constants';
import type { RegistryValues } from './RegistryAssetForm.types';
import {
  readSkillPackage,
  SkillPackageError,
} from './RegistrySkillPackage.utils';

export default function RegistrySkillSource({
  disabled,
  editing,
  form: { watch, setValue },
}: {
  disabled: boolean;
  editing: boolean;
  form: UseFormReturn<RegistryValues>;
}) {
  const { t } = useTranslation();
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const active = useRef<AbortController>();
  useEffect(() => () => active.current?.abort(), []);
  const uploaded = watch('uploadedPackageName');
  const source = watch('uploadMode')
    ? 'Upload'
    : watch('source_type')?.id ?? 'Managed';
  const files = watch('files');
  const options = [
    { id: 'Managed', label: t('label.skill-source-managed'), Icon: Edit01 },
    { id: 'Git', label: t('label.skill-source-git'), Icon: GitBranch01 },
    { id: 'Upload', label: t('label.skill-source-upload'), Icon: File02 },
  ];

  const selectSource = (id: string) => {
    active.current?.abort();
    setError('');
    setLoading(false);
    setValue('uploadMode', id === 'Upload');
    const type = id === 'Git' ? 'Git' : 'Managed';
    setValue('source_type', { id: type, label: type });
    setValue('uploadedPackageName', '');
  };

  const applyPackage = ({
    instructions,
    files: imported,
    metadata,
  }: Awaited<ReturnType<typeof readSkillPackage>>) => {
    setValue('instructions', instructions);
    setValue('files', imported);
    setValue('source_repo', '');
    setValue('source_path', '');
    setValue('source_ref', '');
    setValue('source_license', metadata.license ?? '');
    setValue('trigger', metadata.trigger ?? '');
    setValue('runtime', metadata.runtime ?? '');
    setValue('allowedTools', metadata.allowedTools?.join('\n') ?? '');
    if (!editing && metadata.name) {
      setValue('name', metadata.name);
    }
    if (metadata.displayName) {
      setValue('displayName', metadata.displayName);
    }
    if (metadata.description) {
      setValue('description', metadata.description);
    }
  };

  const importFile = async (file: File | Promise<File> | undefined) => {
    if (disabled) {
      return;
    }
    active.current?.abort();
    const controller = new AbortController();
    active.current = controller;
    setValue('uploadedPackageName', '');
    setError('');
    setLoading(Boolean(file));
    if (!file) {
      setError(t('message.skill-package-one'));

      return;
    }
    try {
      const selected = await file;
      const imported = await readSkillPackage(selected, controller.signal);
      if (controller.signal.aborted) {
        return;
      }
      applyPackage(imported);
      setValue('uploadedPackageName', selected.name);
    } catch (cause) {
      if (!controller.signal.aborted) {
        setError(
          cause instanceof SkillPackageError
            ? t(cause.key, cause.values)
            : t('message.invalid-file')
        );
      }
    } finally {
      if (!controller.signal.aborted) {
        setLoading(false);
      }
    }
  };

  const renderUpload = () => (
    <>
      <DropZone
        aria-label={t('label.skill-source-upload')}
        className="registry-package-drop"
        isDisabled={disabled}
        onDrop={({ items }) => {
          void importFile(
            items.length === 1 && items[0].kind === 'file'
              ? items[0].getFile()
              : undefined
          );
        }}>
        <Box align="center" direction="col" gap={1}>
          <Typography size="text-sm" weight="semibold">
            {t('message.skill-package-drop')}
          </Typography>
          <Typography color="secondary" size="text-xs">
            {t('message.skill-package-hint')}
          </Typography>
          <FileTrigger
            acceptedFileTypes={['.zip', '.skill']}
            data-testid="skill-package-input"
            onSelect={(selected) => {
              if (selected?.length) {
                void importFile(
                  selected.length === 1 ? selected[0] : undefined
                );
              }
            }}>
            <Button
              className="tw:mt-2"
              color="secondary"
              isDisabled={disabled}
              size="sm">
              {t('label.choose-file')}
            </Button>
          </FileTrigger>
        </Box>
      </DropZone>
      {loading && (
        <Typography aria-live="polite" size="text-sm">
          {t('label.loading')}
        </Typography>
      )}
      {error && (
        <Typography color="danger" role="alert" size="text-sm">
          {error}
        </Typography>
      )}
      {uploaded && (
        <Box direction="col" gap={1}>
          <Typography aria-live="polite" size="text-sm" weight="semibold">
            {uploaded}
          </Typography>
          <Box gap={2} wrap="wrap">
            {['SKILL.md', ...(files ?? []).map((file) => file.path)].map(
              (path) => (
                <code className="registry-package-path" key={path}>
                  {path}
                </code>
              )
            )}
          </Box>
        </Box>
      )}
    </>
  );

  return (
    <Box direction="col" gap={3}>
      <RadioGroup
        isDisabled={disabled}
        label={t('label.skill-source')}
        orientation="horizontal"
        value={source}
        onChange={selectSource}>
        <div className="registry-intake-source">
          {options.map(({ id, label, Icon }) => (
            <RadioButton
              indicatorClassName="tw:hidden"
              key={id}
              label={
                <span className="registry-source-option">
                  <Icon aria-hidden="true" />
                  {label}
                </span>
              }
              value={id}
            />
          ))}
        </div>
      </RadioGroup>
      {source === 'Git' && (
        <div className="registry-git-location">
          {SKILL_GIT_FIELDS.map((field) => (
            <RegistryAssetField
              disabled={disabled}
              field={field}
              key={field.path}
              type="aiSkill"
            />
          ))}
        </div>
      )}
      {source === 'Upload' ? (
        renderUpload()
      ) : (
        <Typography className="registry-intake-source-hint" size="text-sm">
          {t(
            source === 'Git'
              ? 'message.registry-git-source'
              : 'message.registry-managed-source'
          )}
        </Typography>
      )}
    </Box>
  );
}
