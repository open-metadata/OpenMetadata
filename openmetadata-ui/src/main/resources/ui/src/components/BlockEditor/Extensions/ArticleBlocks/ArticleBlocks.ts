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

import { mergeAttributes, Node } from '@tiptap/core';
import { ReactNodeViewRenderer } from '@tiptap/react';
import { CATALOG_KINDS } from './catalogItem.types';
import { isAssetType } from './catalogItem.utils';
import CatalogItemView from './CatalogItemView';

export type RuleLevel = 'must' | 'never' | 'should';

const RULE_LEVELS: RuleLevel[] = ['must', 'should', 'never'];

/**
 * Blocks people write in AI mode's article page. They are part of every block editor so that
 * Classic mode shows their text and saves them unchanged, but only that page can add them.
 */
export const RuleBlock = Node.create({
  name: 'articleRule',
  group: 'block',
  content: 'inline*',
  defining: true,

  addAttributes() {
    return {
      level: {
        default: RULE_LEVELS[0],
        parseHTML: ({ dataset }) =>
          RULE_LEVELS.find((level) => level === dataset.level) ??
          RULE_LEVELS[0],
        renderHTML: ({ level }) => ({ 'data-level': level }),
      },
    };
  },

  parseHTML() {
    return [{ tag: 'div[data-type="rule"]' }];
  },

  renderHTML({ HTMLAttributes }) {
    return ['div', mergeAttributes(HTMLAttributes, { 'data-type': 'rule' }), 0];
  },
});

export const AgentNote = Node.create({
  name: 'agentNote',
  group: 'block',
  content: 'inline*',
  defining: true,

  parseHTML() {
    return [{ tag: 'div[data-type="agents"]' }];
  },

  renderHTML() {
    return ['div', { 'data-type': 'agents' }, 0];
  },
});

/** Its first block is the title; the others stay folded until someone opens it. */
export const ToggleBlock = Node.create({
  name: 'articleToggle',
  group: 'block',
  content: 'block+',
  defining: true,

  parseHTML() {
    return [{ tag: 'div[data-type="toggle"]' }];
  },

  renderHTML() {
    return ['div', { 'data-type': 'toggle' }, 0];
  },
});

/** A question people ask, and the SQL that answers it. */
export const VerifiedQuery = Node.create({
  name: 'verifiedQuery',
  group: 'block',
  content: 'text*',
  marks: '',
  code: true,
  defining: true,

  addAttributes() {
    return {
      question: {
        default: '',
        parseHTML: ({ dataset }) => dataset.question ?? '',
        renderHTML: ({ question }) => ({ 'data-question': question }),
      },
    };
  },

  parseHTML() {
    return [
      {
        tag: 'div[data-type="query"]',
        // Text from elsewhere may lack the pre, and a selector that finds nothing would throw.
        contentElement: (dom) => dom.querySelector('pre') ?? dom,
        preserveWhitespace: 'full',
      },
    ];
  },

  renderHTML({ HTMLAttributes }) {
    return [
      'div',
      mergeAttributes(HTMLAttributes, { 'data-type': 'query' }),
      ['pre', 0],
    ];
  },
});

export interface CatalogItemStorage {
  /** A block is being added, whose picker opens at once. */
  isAdding: boolean;
}

declare module '@tiptap/core' {
  interface Storage {
    catalogItem: CatalogItemStorage;
  }
}

/**
 * Something from the catalog, shown as it is now. Only its kinds and id are stored: a name in the
 * text would reach people who may not open the item, through history, search and exports.
 */
export const CatalogItem = Node.create({
  name: 'catalogItem',
  group: 'block',
  atom: true,

  addStorage(): CatalogItemStorage {
    return { isAdding: false };
  },

  addAttributes() {
    return {
      kind: {
        default: CATALOG_KINDS[0],
        parseHTML: ({ dataset }) =>
          CATALOG_KINDS.find((kind) => kind === dataset.kind) ??
          CATALOG_KINDS[0],
        renderHTML: ({ kind }) => ({ 'data-kind': kind }),
      },
      id: {
        default: null,
        parseHTML: ({ dataset }) => dataset.id ?? null,
        renderHTML: ({ id }) => (id ? { 'data-id': id } : {}),
      },
      // Unset for a table, which was all a block could show at first.
      assetType: {
        default: null,
        parseHTML: ({ dataset: { assetType } }) =>
          isAssetType(assetType) ? assetType : null,
        renderHTML: ({ assetType }) =>
          assetType ? { 'data-asset-type': assetType } : {},
      },
    };
  },

  parseHTML() {
    return [{ tag: 'div[data-type="catalog-item"]' }];
  },

  renderHTML({ HTMLAttributes }) {
    return [
      'div',
      mergeAttributes(HTMLAttributes, { 'data-type': 'catalog-item' }),
    ];
  },

  addNodeView() {
    return ReactNodeViewRenderer(CatalogItemView, {
      // The search field and the buttons are used with their own keys and clicks.
      stopEvent: ({ event: { target } }) =>
        target instanceof Element &&
        Boolean(target.closest('a, button, [data-catalog-picker]')),
    });
  },
});
