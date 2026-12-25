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
import { createDocument } from '@tiptap/core';
import { Node, Schema } from '@tiptap/pm/model';
import { TFunction } from 'i18next';
import { lowerFirst } from 'lodash';
import { DateTime } from 'luxon';
import {
  ChangeDescription,
  FieldChange,
} from '../../../../generated/entity/data/page';
import { EntityReference } from '../../../../generated/entity/type';
import { EntityHistory } from '../../../../generated/type/entityHistory';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { formatClientContent } from '../../../../utils/BlockEditorPureUtils';
import { toEditorHtml } from '../../../../utils/BlockEditorUtils';
import { formatVersion } from './ArticlePage.utils';
import { ChangeKind, DocumentComparison } from './documentDiff.utils';

export interface ArticleVersion {
  version: string;
  text: string;
  /** The text of the version before; unset for the first one. */
  previousText?: string;
  /** Whether it changed the text, and not only details such as a tag. */
  hasNewText: boolean;
  updatedBy: string;
  updatedAt: number;
  changeDescription?: ChangeDescription;
}

const FIELD_LABEL_KEYS: Record<string, string> = {
  certification: 'label.certification',
  dataProducts: 'label.data-product-plural',
  displayName: 'label.title',
  domains: 'label.domain-plural',
  extension: 'label.custom-property-plural',
  owners: 'label.owner-plural',
  parent: 'label.parent',
  relatedEntities: 'label.data-asset-plural',
  reviewers: 'label.reviewer-plural',
  tags: 'label.tag-plural',
};

const LINE = 'message.line-with-count';
const BLOCK = 'message.block-with-count';
/** How one kind of block is counted. Written lines of any kind count as lines. */
const BLOCK_COUNT_KEYS: Record<string, string> = {
  agentNote: 'message.agent-note-with-count',
  articleRule: 'message.rule-with-count',
  callout: 'message.callout-with-count',
  heading: 'message.heading-with-count',
  metric: 'message.metric-with-count',
  table: 'message.table-with-count',
  tableLink: 'message.table-link-with-count',
  verifiedQuery: 'message.query-with-count',
};
const CHANGE_KEYS: [ChangeKind, string][] = [
  ['added', 'message.added-blocks'],
  ['changed', 'message.changed-blocks'],
  ['removed', 'message.removed-blocks'],
];

/** The versions of an article, newest first, each with the text it had. */
export const readVersions = ({ versions }: EntityHistory): ArticleVersion[] => {
  const pages = versions.map(
    (version) => JSON.parse(String(version)) as KnowledgePage
  );

  return pages.map((page, index) => {
    const previous = pages.at(index + 1);
    const text = page.description ?? '';
    const previousText = previous && (previous.description ?? '');

    return {
      version: formatVersion(page.version),
      text,
      previousText,
      hasNewText: text !== previousText,
      updatedBy: page.updatedBy ?? '',
      updatedAt: page.updatedAt ?? 0,
      changeDescription: page.changeDescription,
    };
  });
};

/** A stored text the way the editor reads it. */
export const toDocument = (schema: Schema, text: string): Node =>
  createDocument(toEditorHtml(formatClientContent(text)), schema);

const getCountKey = ({ type, attrs }: Node): string => {
  const name = type.name === 'catalogItem' ? attrs.kind : type.name;
  const kind =
    type.name === 'catalogItem' && name === 'table' ? 'tableLink' : name;

  return BLOCK_COUNT_KEYS[kind] ?? LINE;
};

/** For example "Added 1 rule, changed 2 lines". */
export const summarizeText = (
  t: TFunction,
  { blocks }: Pick<DocumentComparison, 'blocks'>
): string => {
  const parts = CHANGE_KEYS.flatMap(([kind, key]) => {
    const changed = blocks[kind];
    const countKeys = [...new Set(changed.map(getCountKey))];
    const countKey = countKeys.length === 1 ? countKeys[0] : BLOCK;

    return changed.length > 0
      ? [t(key, { blocks: t(countKey, { count: changed.length }) })]
      : [];
  });

  return (
    parts
      .map((part, index) => (index > 0 ? lowerFirst(part) : part))
      .join(', ') || t('message.no-text-changes')
  );
};

const parseList = <T>(value: unknown): T[] => {
  const parsed = typeof value === 'string' ? JSON.parse(value) : value;

  return Array.isArray(parsed) ? parsed : [];
};

const getTagNames = ({ newValue, oldValue }: FieldChange) =>
  parseList<TagLabel>(newValue ?? oldValue)
    .map(({ displayName, name, tagFQN }) => displayName || name || tagFQN)
    .join(', ');

const summarizeField = (
  t: TFunction,
  change: FieldChange,
  isAdded: boolean
): string | undefined => {
  if (change.name === 'tags') {
    return t(isAdded ? 'message.added-the-tag' : 'message.removed-the-tag', {
      name: getTagNames(change),
    });
  }
  if (change.name === 'relatedEntities') {
    const count = parseList<EntityReference>(
      change.newValue ?? change.oldValue
    ).length;

    return t(
      isAdded ? 'message.linked-data-assets' : 'message.unlinked-data-assets',
      { count }
    );
  }

  return undefined;
};

/** For a version that left the text alone, for example "Added the tag Keep". */
export const summarizeDetails = (
  t: TFunction,
  { changeDescription }: Pick<ArticleVersion, 'changeDescription'>
): string => {
  const {
    fieldsAdded = [],
    fieldsDeleted = [],
    fieldsUpdated = [],
  } = changeDescription ?? {};
  const others: string[] = fieldsUpdated.map(({ name }) => name ?? '');
  const summarize = (changes: FieldChange[], isAdded: boolean) =>
    changes.flatMap((change) => {
      const summary = summarizeField(t, change, isAdded);
      if (!summary) {
        others.push(change.name ?? '');
      }

      return summary ? [summary] : [];
    });
  const parts = [
    ...summarize(fieldsAdded, true),
    ...summarize(fieldsDeleted, false),
  ];
  const labels = new Set(
    others.map((name) => t(FIELD_LABEL_KEYS[name] ?? 'label.detail-plural'))
  );
  if (labels.size > 0 || parts.length === 0) {
    parts.push(
      t('message.changed-fields', {
        fields: [...labels].join(', ') || t('label.detail-plural'),
      })
    );
  }

  return parts
    .map((part, index) => (index > 0 ? lowerFirst(part) : part))
    .join(', ');
};

/** For example "Today, 12:17 PM", or "Dec 14, 8:59 PM". */
export const formatVersionTime = (
  t: TFunction,
  millis: number,
  now: DateTime = DateTime.now()
): string => {
  const time = DateTime.fromMillis(millis);
  if (time.hasSame(now, 'day')) {
    return `${t('label.today')}, ${time.toLocaleString(DateTime.TIME_SIMPLE)}`;
  }

  return time.toLocaleString({
    month: 'short',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
    ...(!time.hasSame(now, 'year') && { year: 'numeric' }),
  });
};
