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
  Card,
  Input,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ArrowDown,
  ArrowUp,
  Plus,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import type { TFunction } from 'i18next';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { TagSource } from '../../../generated/entity/data/container';
import { LabelType, State, TagLabel } from '../../../generated/type/tagLabel';
import { createArchitectureLayerMatcher } from '../../../utils/Lineage/architectureLayer.utils';
import {
  ArchitectureLayerDraft,
  ArchitectureLayerDraftErrors,
  createLayerDraft,
  getLayerDraftErrors,
  isLayerWithoutRules,
  MAX_ARCHITECTURE_LAYERS,
  moveItem,
  toArchitectureLayers,
} from '../../../utils/Lineage/architectureLayerEditor.utils';
import TagSuggestion from '../../common/TagSuggestion/TagSuggestion';
import HexColorField from '../../discovery/personal-space/Profile/tabs/platform-settings/HexColorField';

export interface ArchitectureLayersEditorProps {
  value: ArchitectureLayerDraft[];
  onChange: (value: ArchitectureLayerDraft[]) => void;
  /** Show each layer's errors; set once a save was tried. */
  showErrors?: boolean;
  /** The form-level error, shown under the list. */
  error?: string;
}

type LayerError =
  ArchitectureLayerDraftErrors[keyof ArchitectureLayerDraftErrors];

/** Translates an error, and the values in it that are translation keys too. */
const translateError = (t: TFunction, error: LayerError) => {
  if (!error) {
    return undefined;
  }
  const values = Object.fromEntries(
    Object.entries(error.values ?? {}).map(([name, value]) => [
      name,
      typeof value === 'string' && /^(label|message)\./.test(value)
        ? t(value)
        : value,
    ])
  );

  return t(error.key, values);
};

const toTagLabels = (tags: string[]): TagLabel[] =>
  tags.map((tagFQN) => ({
    tagFQN,
    name: tagFQN.split('.').pop(),
    source: TagSource.Classification,
    labelType: LabelType.Manual,
    state: State.Confirmed,
  }));

interface LayerCardProps {
  draft: ArchitectureLayerDraft;
  index: number;
  count: number;
  errors?: ArchitectureLayerDraftErrors;
  onChange: (draft: ArchitectureLayerDraft) => void;
  onMove: (step: -1 | 1) => void;
  onRemove: () => void;
}

const LayerCard = ({
  draft,
  index,
  count,
  errors = {},
  onChange,
  onMove,
  onRemove,
}: LayerCardProps) => {
  const { t } = useTranslation();
  const testId = `architecture-layer-${index}`;
  const nameError = translateError(t, errors.name);
  const colorError = translateError(t, errors.color);
  const patternsError = translateError(t, errors.fqnPatterns);
  const tagsError = translateError(t, errors.tags);
  const update = (patch: Partial<ArchitectureLayerDraft>) =>
    onChange({ ...draft, ...patch });

  return (
    <Card data-testid={testId}>
      <Card.Content>
        <Box direction="col" gap={3}>
          <Box align="center" justify="between">
            <Typography size="text-sm" weight="semibold">
              {t('label.layer-number', { number: index + 1 })}
            </Typography>
            <Box gap={1}>
              <ButtonUtility
                data-testid={`${testId}-move-up`}
                icon={ArrowUp}
                isDisabled={index === 0}
                size="sm"
                tooltip={t('label.move-up')}
                onPress={() => onMove(-1)}
              />
              <ButtonUtility
                data-testid={`${testId}-move-down`}
                icon={ArrowDown}
                isDisabled={index === count - 1}
                size="sm"
                tooltip={t('label.move-down')}
                onPress={() => onMove(1)}
              />
              <ButtonUtility
                data-testid={`${testId}-remove`}
                icon={Trash01}
                size="sm"
                tooltip={t('label.remove-entity', { entity: t('label.layer') })}
                onPress={onRemove}
              />
            </Box>
          </Box>
          <Input
            isRequired
            hint={nameError}
            inputDataTestId={`${testId}-name`}
            isInvalid={Boolean(nameError)}
            label={t('label.name')}
            value={draft.name}
            onChange={(name) => update({ name })}
          />
          <Box direction="col" gap={2}>
            <Typography size="text-sm" weight="medium">
              {t('label.color')}
            </Typography>
            <HexColorField
              isInvalid={Boolean(colorError)}
              label={t('label.color')}
              name={testId}
              value={draft.color}
              onChange={(color) => update({ color })}
            />
            {colorError ? (
              <Typography className="tw:text-error-primary" size="text-sm">
                {colorError}
              </Typography>
            ) : (
              <Typography className="tw:text-tertiary" size="text-sm">
                {t('message.architecture-layer-default-color')}
              </Typography>
            )}
          </Box>
          <TextArea
            data-testid={`${testId}-fqn-patterns`}
            hint={patternsError ?? t('message.fqn-patterns-hint')}
            isInvalid={Boolean(patternsError)}
            label={t('label.fqn-pattern-plural')}
            placeholder="*.*.bronze.*"
            rows={3}
            value={draft.fqnPatterns}
            onChange={(fqnPatterns) => update({ fqnPatterns })}
          />
          <Box direction="col" gap={1}>
            <TagSuggestion
              label={t('label.tag-plural')}
              value={toTagLabels(draft.tags)}
              onChange={(tags) =>
                update({ tags: tags.map((tag) => tag.tagFQN) })
              }
            />
            {tagsError && (
              <Typography className="tw:text-error-primary" size="text-sm">
                {tagsError}
              </Typography>
            )}
          </Box>
          {isLayerWithoutRules(draft) && !patternsError && (
            <Typography
              className="tw:text-warning-primary"
              data-testid={`${testId}-no-rules`}
              size="text-sm">
              {t('message.architecture-layer-no-match-rule')}
            </Typography>
          )}
        </Box>
      </Card.Content>
    </Card>
  );
};

/**
 * Tries the FQN patterns of the layers being edited on an FQN, with the same
 * matcher the lineage canvas uses, so an admin can check a pattern before
 * saving it.
 */
const PatternTester = ({ drafts }: { drafts: ArchitectureLayerDraft[] }) => {
  const { t } = useTranslation();
  const [fqn, setFqn] = useState('');
  const matcher = useMemo(
    () => createArchitectureLayerMatcher(toArchitectureLayers(drafts)),
    [drafts]
  );
  const trimmed = fqn.trim();
  const match = trimmed ? matcher({ fullyQualifiedName: trimmed }) : undefined;

  let result = t('message.architecture-layer-test-hint');
  if (trimmed) {
    result = match
      ? t('message.architecture-layer-test-match', { layer: match.layer.name })
      : t('message.architecture-layer-test-no-match');
  }

  return (
    <Box direction="col" gap={2}>
      <Input
        inputDataTestId="architecture-layer-test-fqn"
        label={t('label.test-fqn')}
        placeholder="mysql.shop.bronze.orders"
        value={fqn}
        onChange={setFqn}
      />
      <Typography
        className="tw:text-tertiary"
        data-testid="architecture-layer-test-result"
        size="text-sm">
        {result}
      </Typography>
    </Box>
  );
};

/**
 * Edits the ordered architecture layers of the lineage settings. Used by both
 * lineage settings forms, so they edit layers the same way.
 */
const ArchitectureLayersEditor = ({
  value,
  onChange,
  showErrors = false,
  error,
}: ArchitectureLayersEditorProps) => {
  const { t } = useTranslation();
  const errors = useMemo(
    () => (showErrors ? getLayerDraftErrors(value) : {}),
    [showErrors, value]
  );
  const isFull = value.length >= MAX_ARCHITECTURE_LAYERS;

  const updateAt = (index: number, draft: ArchitectureLayerDraft) =>
    onChange(value.map((item, i) => (i === index ? draft : item)));

  return (
    <Box data-testid="architecture-layers-editor" direction="col" gap={3}>
      <Box direction="col" gap={1}>
        <Typography size="text-sm" weight="medium">
          {t('label.architecture-layer-plural')}
        </Typography>
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('message.architecture-layers-description')}
        </Typography>
      </Box>
      {value.map((draft, index) => (
        <LayerCard
          count={value.length}
          draft={draft}
          errors={errors[draft.key]}
          index={index}
          key={draft.key}
          onChange={(next) => updateAt(index, next)}
          onMove={(step) => onChange(moveItem(value, index, step))}
          onRemove={() => onChange(value.filter((_, i) => i !== index))}
        />
      ))}
      <Box align="center" gap={2}>
        <Button
          color="secondary"
          data-testid="add-architecture-layer"
          iconLeading={Plus}
          isDisabled={isFull}
          size="sm"
          onClick={() => onChange([...value, createLayerDraft()])}>
          {t('label.add-entity', { entity: t('label.layer') })}
        </Button>
        {isFull && (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.architecture-layer-limit', {
              count: MAX_ARCHITECTURE_LAYERS,
            })}
          </Typography>
        )}
      </Box>
      {error && (
        <Typography
          className="tw:text-error-primary"
          data-testid="architecture-layers-error"
          size="text-sm">
          {error}
        </Typography>
      )}
      {value.length > 0 && <PatternTester drafts={value} />}
    </Box>
  );
};

export default ArchitectureLayersEditor;
