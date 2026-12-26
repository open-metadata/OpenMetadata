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
  Button,
  ButtonUtility,
  Card,
  Divider,
  HintText,
  Input,
  Tag,
  TagGroup,
  TagList,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, Trash01 } from '@openmetadata/ui-core-components/icons';
import { kebabCase } from 'lodash';
import { Fragment, useRef, useState } from 'react';
import { Control, useFieldArray } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import type { AISkillFile } from '../../../generated/entity/ai/aiSkill';
import type { MCPTool } from '../../../generated/entity/ai/mcpServer';
import type { RegistryValues } from './RegistryAssetForm.types';

const MAX_FILES = 32;
const TOOL_FLAGS = ['readsData', 'writesData', 'deletesData', 'sideEffects'];
const EMPTY_DRAFT = { name: '', description: '', kind: 'Reference', flags: [] };

type Draft = {
  name: string;
  description: string;
  kind: string;
  flags: string[];
};

const toolFlags = (tool: MCPTool) =>
  TOOL_FLAGS.filter((flag) =>
    flag === 'sideEffects'
      ? tool.sideEffects
      : tool.dataAccess?.[flag as keyof typeof tool.dataAccess]
  );

const flagLabel = (flag: string) =>
  flag === 'sideEffects'
    ? 'label.has-side-effects'
    : `label.${kebabCase(flag)}`;

const lineCount = (content = '') => (content ? content.split('\n').length : 0);

export default function RegistryPackageFields({
  disabled,
  name,
  control,
}: {
  disabled: boolean;
  control: Control<RegistryValues>;
  name: 'tools' | 'files';
}) {
  const { t } = useTranslation();
  const files = name === 'files';
  const [draft, setDraft] = useState<Draft>();
  const open = useRef(false);
  open.current = Boolean(draft);
  const { fields, append, remove } = useFieldArray({
    control,
    name,
    rules: {
      validate: () =>
        !open.current ||
        t('message.registry-finish-item-first', {
          item: t(files ? 'label.file' : 'label.tool').toLowerCase(),
        }),
    },
  });
  const error = control.getFieldState(name).error;
  const title = t(files ? 'label.supporting-files' : 'label.tool-plural');
  const nameLabel = t(files ? 'label.file-path' : 'label.tool-name');

  const add = () => {
    if (!draft?.name.trim()) {
      return;
    }
    append(
      files
        ? {
            path: draft.name.trim(),
            kind: draft.kind.trim() || 'Reference',
            content: draft.description,
          }
        : {
            name: draft.name.trim(),
            description: draft.description.trim(),
            sideEffects: draft.flags.includes('sideEffects'),
            dataAccess: Object.fromEntries(
              TOOL_FLAGS.slice(0, 3).map((flag) => [
                flag,
                draft.flags.includes(flag),
              ])
            ),
          }
    );
    setDraft(undefined);
  };

  const renderRow = (item: MCPTool | AISkillFile, index: number) => {
    const tool = item as MCPTool;
    const file = item as AISkillFile;
    const badges = files ? [file.kind] : toolFlags(tool);

    return (
      <Box align="center" className="tw:px-4 tw:py-3" gap={3}>
        <Box className="tw:min-w-0 tw:flex-1" direction="col">
          <Typography ellipsis className="tw:font-mono" size="text-sm">
            {files ? file.path : tool.name}
          </Typography>
          <Typography ellipsis color="secondary" size="text-xs">
            {files
              ? t('label.line-count', { count: lineCount(file.content) })
              : tool.description}
          </Typography>
        </Box>
        {badges.map((badge) => (
          <Badge color="gray" key={badge} size="sm" type="modern">
            {files ? badge : t(flagLabel(badge))}
          </Badge>
        ))}
        <ButtonUtility
          aria-label={t('label.remove')}
          color="tertiary"
          icon={Trash01}
          isDisabled={disabled}
          size="sm"
          tooltip={t('label.remove')}
          onPress={() => remove(index)}
        />
      </Box>
    );
  };

  const renderDraft = (current: Draft) => (
    <Box className="tw:p-4" direction="col" gap={3}>
      <Box gap={3}>
        <Input
          aria-label={nameLabel}
          className="tw:flex-1"
          inputClassName={files ? 'tw:font-mono' : undefined}
          placeholder={nameLabel}
          value={current.name}
          onChange={(value) => setDraft({ ...current, name: value })}
        />
        {files ? (
          <Input
            aria-label={t('label.file-kind')}
            className="tw:w-40"
            placeholder={t('label.file-kind')}
            value={current.kind}
            onChange={(value) => setDraft({ ...current, kind: value })}
          />
        ) : (
          <Input
            aria-label={t('label.description')}
            className="tw:flex-2"
            placeholder={t('label.what-it-does')}
            value={current.description}
            onChange={(value) => setDraft({ ...current, description: value })}
          />
        )}
      </Box>
      {files && (
        <TextArea
          aria-label={t('label.content')}
          placeholder={t('label.content')}
          rows={4}
          textAreaClassName="tw:font-mono"
          value={current.description}
          onChange={(value) => setDraft({ ...current, description: value })}
        />
      )}
      <Box align="center" gap={3}>
        {!files && (
          <TagGroup
            className="tw:flex-1"
            label={t('label.data-access')}
            selectedKeys={current.flags}
            selectionMode="multiple"
            size="md"
            onSelectionChange={(keys) =>
              setDraft({ ...current, flags: [...keys].map(String) })
            }>
            <TagList className="tw:flex tw:flex-wrap tw:gap-2">
              {TOOL_FLAGS.map((flag) => (
                <Tag id={flag} key={flag}>
                  {t(flagLabel(flag))}
                </Tag>
              ))}
            </TagList>
          </TagGroup>
        )}
        <Box className="tw:ml-auto" gap={2}>
          <Button
            color="tertiary"
            size="sm"
            onPress={() => setDraft(undefined)}>
            {t('label.cancel')}
          </Button>
          <Button isDisabled={!current.name.trim()} size="sm" onPress={add}>
            {t('label.add')}
          </Button>
        </Box>
      </Box>
    </Box>
  );

  return (
    <Box className="tw:gap-1.5" direction="col">
      <Typography size="text-sm" weight="medium">
        {title}
      </Typography>
      <Card size="sm">
        {fields.map((item, index) => (
          <Fragment key={item.id}>
            {index > 0 && <Divider />}
            {renderRow(item, index)}
          </Fragment>
        ))}
        {fields.length > 0 && <Divider />}
        {draft ? (
          renderDraft(draft)
        ) : (
          <Box className="tw:px-4 tw:py-3">
            <Button
              color="link-color"
              iconLeading={Plus}
              isDisabled={disabled || (files && fields.length >= MAX_FILES)}
              size="sm"
              onPress={() => setDraft(EMPTY_DRAFT)}>
              {t('label.add-entity', {
                entity: t(files ? 'label.file' : 'label.tool'),
              })}
            </Button>
          </Box>
        )}
      </Card>
      {error?.root?.message && (
        <HintText isInvalid>{error.root.message}</HintText>
      )}
    </Box>
  );
}
