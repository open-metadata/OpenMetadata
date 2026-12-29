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
  ArticleBlockText,
  ArticleCode,
  ArticleDataAsset,
  ArticleIncident,
  ArticleMetric,
  ArticleQuality,
} from '@openmetadata/ui-core-components/icons';
import { ArticleTemplate, ImportOrigin } from './NewArticle.types';

/** The longest description the server takes. */
export const MAX_BRIEF_LENGTH = 4000;

export const ARTICLE_TEMPLATES: ArticleTemplate[] = [
  {
    id: 'blank',
    icon: ArticleBlockText,
    label: 'label.blank',
    description: 'message.template-blank',
  },
  {
    id: 'metric-definition',
    icon: ArticleMetric,
    label: 'label.metric-definition',
    description: 'message.template-metric-definition',
    content: 'message.template-metric-definition-content',
  },
  {
    id: 'policy',
    icon: ArticleQuality,
    label: 'label.policy',
    description: 'message.template-policy',
    content: 'message.template-policy-content',
  },
  {
    id: 'runbook',
    icon: ArticleCode,
    label: 'label.runbook',
    description: 'message.template-runbook',
    content: 'message.template-runbook-content',
  },
  {
    id: 'data-product-guide',
    icon: ArticleDataAsset,
    label: 'label.data-product-guide',
    description: 'message.template-data-product-guide',
    content: 'message.template-data-product-guide-content',
  },
  {
    id: 'incident-review',
    icon: ArticleIncident,
    label: 'label.incident-review',
    description: 'message.template-incident-review',
    content: 'message.template-incident-review-content',
  },
];

const MARKDOWN_FILES = '.md,.markdown';
const WORD_FILES = '.docx';

export const IMPORT_ORIGINS: ImportOrigin[] = [
  {
    id: 'notion',
    name: 'Notion',
    steps: 'message.import-from-notion',
    accept: MARKDOWN_FILES,
  },
  {
    id: 'confluence',
    name: 'Confluence',
    steps: 'message.import-from-confluence',
    accept: '.doc',
  },
  {
    id: 'google-docs',
    name: 'Google Docs',
    steps: 'message.import-from-google-docs',
    accept: `${MARKDOWN_FILES},${WORD_FILES}`,
  },
  { id: 'word', name: 'Word', accept: WORD_FILES },
  { id: 'markdown', name: 'Markdown', accept: MARKDOWN_FILES },
];
