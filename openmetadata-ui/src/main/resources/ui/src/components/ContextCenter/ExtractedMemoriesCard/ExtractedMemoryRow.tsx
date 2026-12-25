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
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Eye, EyeOff } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextMemory } from '../../../generated/entity/context/contextMemory';
import { getEntityName } from '../../../utils/EntityNameUtils';

export interface ExtractedMemoryRowProps {
  memory: ContextMemory;
  isSelected?: boolean;
  /** Set once the person has forgotten the memory here; the row then only offers Undo. */
  isForgotten?: boolean;
  /** What a click on the memory does: opens it, or marks its passage. */
  onClick: () => void;
  /** Opens the memory, when a click does something else. */
  onOpen?: () => void;
  onForget?: () => void;
  onUndoForget?: () => void;
}

const ExtractedMemoryRow: FC<ExtractedMemoryRowProps> = ({
  memory,
  isSelected = false,
  isForgotten = false,
  onClick,
  onOpen,
  onForget,
  onUndoForget,
}) => {
  const { t } = useTranslation();

  if (isForgotten) {
    return (
      <Box
        align="center"
        className="tw:py-1.5"
        data-testid={`forgotten-memory-${memory.id}`}
        gap={2}
        justify="between">
        <Typography color="secondary" size="text-sm">
          {t('message.memory-forgotten')}
        </Typography>
        <Button
          color="link-color"
          data-testid={`undo-forget-${memory.id}`}
          size="sm"
          onClick={onUndoForget}>
          {t('label.undo')}
        </Button>
      </Box>
    );
  }

  return (
    <Box align="center" gap={1}>
      <button
        aria-pressed={onOpen ? isSelected : undefined}
        className={classNames(
          'tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:text-left tw:py-1.5 tw:-mx-2 tw:px-2 tw:rounded-md tw:cursor-pointer tw:hover:bg-primary_hover',
          { 'tw:bg-active': isSelected }
        )}
        data-testid={`extracted-memory-${memory.id}`}
        type="button"
        onClick={onClick}>
        <Typography
          ellipsis
          className="tw:text-primary"
          size="text-sm"
          weight="medium">
          {memory.title ?? getEntityName(memory)}
        </Typography>
        {memory.question && (
          <Typography ellipsis className="tw:text-quaternary" size="text-xs">
            {memory.question}
          </Typography>
        )}
      </button>
      {onOpen ? (
        <ButtonUtility
          data-testid={`open-memory-${memory.id}`}
          icon={Eye}
          size="xs"
          tooltip={t('label.view-entity', { entity: t('label.memory') })}
          onPress={onOpen}
        />
      ) : null}
      {onForget ? (
        <ButtonUtility
          data-testid={`forget-memory-${memory.id}`}
          icon={EyeOff}
          size="xs"
          tooltip={t('label.forget')}
          onPress={onForget}
        />
      ) : null}
    </Box>
  );
};

export default ExtractedMemoryRow;
