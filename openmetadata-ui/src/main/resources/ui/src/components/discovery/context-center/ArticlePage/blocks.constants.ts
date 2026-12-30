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
  ArticleAgent,
  ArticleBlockBullets,
  ArticleBlockDivider,
  ArticleBlockHeading,
  ArticleBlockImage,
  ArticleBlockLineage,
  ArticleBlockNumbers,
  ArticleBlockQuote,
  ArticleBlockTable,
  ArticleBlockText,
  ArticleBlockTodo,
  ArticleCode,
  ArticleDataAsset,
  ArticleMetric,
  ArticleNote,
  ArticleQuality,
  ArticleRun,
  ArticleTerm,
  ArticleToggle,
  IconProps,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { BlockType } from './blocks.utils';

export interface BlockMenuItem {
  type: BlockType;
  labelKey: string;
  Icon: FC<IconProps>;
  /** How the block starts in Markdown, shown as a hint. */
  markdown: string;
}

export interface BlockMenuGroup {
  labelKey: string;
  items: BlockMenuItem[];
}

export const BLOCK_MENU: BlockMenuGroup[] = [
  {
    labelKey: 'label.text',
    items: [
      {
        type: 'text',
        labelKey: 'label.text',
        Icon: ArticleBlockText,
        markdown: '',
      },
      {
        type: 'heading',
        labelKey: 'label.heading',
        Icon: ArticleBlockHeading,
        markdown: '##',
      },
      {
        type: 'smallHeading',
        labelKey: 'label.small-heading',
        Icon: ArticleBlockHeading,
        markdown: '###',
      },
      {
        type: 'bullets',
        labelKey: 'label.bulleted-list',
        Icon: ArticleBlockBullets,
        markdown: '-',
      },
      {
        type: 'numbers',
        labelKey: 'label.numbered-list',
        Icon: ArticleBlockNumbers,
        markdown: '1.',
      },
      {
        type: 'todo',
        labelKey: 'label.to-do',
        Icon: ArticleBlockTodo,
        markdown: '- [ ]',
      },
      {
        type: 'quote',
        labelKey: 'label.quote',
        Icon: ArticleBlockQuote,
        markdown: '>',
      },
      {
        type: 'divider',
        labelKey: 'label.divider',
        Icon: ArticleBlockDivider,
        markdown: '---',
      },
    ],
  },
  {
    labelKey: 'label.for-people-and-agents',
    items: [
      {
        type: 'rule',
        labelKey: 'label.rule',
        Icon: ArticleQuality,
        markdown: ':::rule',
      },
      {
        type: 'query',
        labelKey: 'label.verified-query',
        Icon: ArticleRun,
        markdown: '```sql verified',
      },
      {
        type: 'agents',
        labelKey: 'label.agent-note',
        Icon: ArticleAgent,
        markdown: ':::agents',
      },
      {
        type: 'callout',
        labelKey: 'label.callout',
        Icon: ArticleNote,
        markdown: '> [!NOTE]',
      },
      {
        type: 'toggle',
        labelKey: 'label.toggle',
        Icon: ArticleToggle,
        markdown: ':::details',
      },
      {
        type: 'code',
        labelKey: 'label.code',
        Icon: ArticleCode,
        markdown: '```',
      },
      {
        type: 'grid',
        labelKey: 'label.table',
        Icon: ArticleBlockTable,
        markdown: '| a | b |',
      },
      {
        type: 'image',
        labelKey: 'label.image',
        Icon: ArticleBlockImage,
        markdown: '![ ]( )',
      },
    ],
  },
  {
    labelKey: 'label.live-from-the-catalog',
    items: [
      {
        type: 'table',
        labelKey: 'label.data-asset',
        Icon: ArticleDataAsset,
        markdown: '::table',
      },
      {
        type: 'metric',
        labelKey: 'label.metric',
        Icon: ArticleMetric,
        markdown: '::metric',
      },
      {
        type: 'term',
        labelKey: 'label.glossary-term',
        Icon: ArticleTerm,
        markdown: '::term',
      },
      {
        type: 'lineage',
        labelKey: 'label.lineage',
        Icon: ArticleBlockLineage,
        markdown: '::lineage',
      },
      {
        type: 'quality',
        labelKey: 'label.data-quality',
        Icon: ArticleQuality,
        markdown: '::quality',
      },
    ],
  },
];

/** The kinds the menu of a block offers to change it into. */
export const TURN_INTO: Array<Pick<BlockMenuItem, 'labelKey' | 'type'>> = [
  { type: 'text', labelKey: 'label.text' },
  { type: 'heading', labelKey: 'label.heading' },
  { type: 'bullets', labelKey: 'label.bullet' },
  { type: 'rule', labelKey: 'label.rule' },
  { type: 'callout', labelKey: 'label.callout' },
  { type: 'agents', labelKey: 'label.agent-note' },
];
