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
  ClassificationTag,
  GlossaryTag,
  Tooltip,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { startCase } from 'lodash';
import type { CSSProperties } from 'react';
import { SEMICOLON_SPLITTER } from '../../../../constants/regex.constants';
import { reduceColorOpacity } from '../../../../utils/ColorUtils';
import Fqn from '../../../../utils/Fqn';
import { removeOuterEscapes } from '../../../../utils/StringUtils';
import './csv-cell-preview.less';

// The same chips tags and glossary terms use everywhere else in the app.
const TAG_CHIP_BY_COLUMN: Record<
  string,
  typeof ClassificationTag | typeof GlossaryTag
> = {
  tags: ClassificationTag,
  glossaryTerms: GlossaryTag,
  relatedTerms: GlossaryTag,
};

const CHIP_VARIANT_BY_COLUMN: Record<string, string> = {
  tiers: 'tier',
  domains: 'domain',
  dataProducts: 'product',
  extension: 'prop',
  relatedMetrics: 'metric',
};

const CHIP_FALLBACK_COLORS: Record<string, string> = {
  domains: '#1570ef',
  dataProducts: '#1570ef',
  tiers: '#5925dc',
};

// Grey pill; tier and domain chips repaint it through getChipStyle.
const CHIP_CLASS =
  'csv-chip tw:max-w-40 tw:shrink-0 tw:truncate tw:rounded-md tw:bg-utility-gray-100 tw:px-2 tw:py-0.5 tw:text-[length:var(--tw-text-xs)] tw:font-medium tw:text-utility-gray-700';

const AVATAR_COLUMNS = new Set(['owners', 'owner', 'reviewers']);
const HIERARCHY_SEPARATOR = ' / ';

const AVATAR_PALETTE = [
  'avatar-0',
  'avatar-1',
  'avatar-2',
  'avatar-3',
  'avatar-4',
  'avatar-5',
];

const getAvatarClass = (seed: string) => {
  let hash = 0;
  for (let i = 0; i < seed.length; i++) {
    hash = (hash + seed.charCodeAt(i)) % AVATAR_PALETTE.length;
  }

  return AVATAR_PALETTE[hash];
};

const getInitials = (label: string) => {
  const parts = label.replace(/[_-]/g, ' ').split(/\s+/).filter(Boolean);

  if (parts.length > 1) {
    return parts
      .slice(0, 2)
      .map((part) => part.charAt(0).toUpperCase())
      .join('');
  }

  return label.slice(0, 2).toUpperCase();
};

const isHexColor = (color: string) =>
  /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.test(color);

const getChipStyle = (
  column: string,
  item: string,
  itemStyles?: Record<string, string>
): CSSProperties | undefined => {
  const color = itemStyles?.[item] ?? CHIP_FALLBACK_COLORS[column];

  if (!color) {
    return undefined;
  }

  return {
    backgroundColor: isHexColor(color)
      ? reduceColorOpacity(color, 0.08)
      : undefined,
    color,
  };
};

// Owner/reviewer values are serialized as "type:name" (e.g. "user:admin",
// "team:Finance"); show the readable name with an initial avatar.
const parseEntity = (raw: string) => {
  const [type, name] = raw.split(':');
  const label = name ?? type;

  return { type: name ? type : 'user', label };
};

const getGlossaryTermLabel = (item: string) => {
  try {
    const hierarchy = Fqn.split(item).filter(Boolean);

    return hierarchy.length > 1 ? hierarchy.join(HIERARCHY_SEPARATOR) : item;
  } catch {
    return item;
  }
};

const parseCustomPropertyItems = (value: string) =>
  (value ?? '')
    .split(SEMICOLON_SPLITTER)
    .map(removeOuterEscapes)
    .map((item) => {
      const [key, ...valueParts] = item.split(':');
      const customPropertyValue = removeOuterEscapes(
        valueParts.join(':').trim()
      );

      return {
        key: key.trim(),
        label: startCase(key.trim()),
        value: customPropertyValue,
      };
    })
    .filter(({ key, value }) => key && value);

export interface CsvCellPreviewProps {
  column: string;
  itemStyles?: Record<string, string>;
  value: string;
}

const CsvCellPreview = ({ column, itemStyles, value }: CsvCellPreviewProps) => {
  const items = (value ?? '')
    .split(';')
    .map((item) => removeOuterEscapes(item.trim()))
    .filter(Boolean);

  let content = (
    <span className="csv-cell-empty tw:text-utility-gray-400">—</span>
  );

  if (column === 'extension') {
    const customPropertyItems = parseCustomPropertyItems(value);

    if (customPropertyItems.length) {
      content = (
        <Box
          align="center"
          className="tw:min-w-0 tw:overflow-hidden"
          gap={2}
          wrap="wrap">
          {customPropertyItems.map((item) => (
            <Tooltip
              excludeTriggerFromTabOrder
              key={item.key}
              title={`${item.label}: ${item.value}`}>
              <span className={classNames(CHIP_CLASS, 'csv-chip-prop')}>
                {item.label}:{' '}
                <span className="csv-chip-value tw:font-semibold tw:text-utility-gray-900">
                  {item.value}
                </span>
              </span>
            </Tooltip>
          ))}
        </Box>
      );
    }
  } else if (items.length && AVATAR_COLUMNS.has(column)) {
    content = (
      <Box
        align="center"
        className="tw:min-w-0 tw:gap-1.5 tw:overflow-hidden"
        wrap="wrap">
        {items.map((item) => {
          const { label } = parseEntity(item);

          return (
            <Tooltip excludeTriggerFromTabOrder key={item} title={label}>
              <span className="csv-owner-chip tw:inline-flex tw:max-w-45 tw:shrink-0 tw:items-center tw:gap-1.5">
                <span
                  className={classNames(
                    'csv-owner-avatar tw:inline-flex tw:size-6 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:text-[length:var(--tw-text-xs)] tw:font-semibold tw:text-white',
                    getAvatarClass(label)
                  )}>
                  {getInitials(label)}
                </span>
                <span className="csv-owner-name tw:truncate tw:text-[length:var(--tw-text-sm)] tw:text-utility-gray-800">
                  {label}
                </span>
              </span>
            </Tooltip>
          );
        })}
      </Box>
    );
  } else if (items.length && TAG_CHIP_BY_COLUMN[column]) {
    const TagChip = TAG_CHIP_BY_COLUMN[column];
    // Some grid columns use a monospace cell font; tag chips are sans everywhere else.
    content = (
      <Box
        align="center"
        className="tw:min-w-0 tw:gap-1.5 tw:overflow-hidden tw:font-body"
        wrap="wrap">
        {items.map((item) => (
          <TagChip
            className={`csv-chip-${column === 'tags' ? 'tag' : 'glossary'}`}
            color={itemStyles?.[item]}
            key={item}
            label={
              column === 'glossaryTerms' ? getGlossaryTermLabel(item) : item
            }
            size="sm"
            tooltip={item}
          />
        ))}
      </Box>
    );
  } else if (items.length) {
    const variant = CHIP_VARIANT_BY_COLUMN[column] ?? 'default';
    content = (
      <Box
        align="center"
        className="tw:min-w-0 tw:gap-1.5 tw:overflow-hidden"
        wrap="wrap">
        {items.map((item) => {
          const label =
            column === 'glossaryTerms' ? getGlossaryTermLabel(item) : item;

          return (
            <Tooltip excludeTriggerFromTabOrder key={item} title={item}>
              <span
                className={classNames(CHIP_CLASS, `csv-chip-${variant}`)}
                style={getChipStyle(column, item, itemStyles)}>
                {label}
              </span>
            </Tooltip>
          );
        })}
      </Box>
    );
  }

  return content;
};

export default CsvCellPreview;
