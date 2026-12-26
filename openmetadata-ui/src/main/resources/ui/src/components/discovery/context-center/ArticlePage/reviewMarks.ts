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

import { Editor, Extension } from '@tiptap/core';
import type { Node as DocumentNode } from '@tiptap/pm/model';
import { EditorState, Plugin, PluginKey, Transaction } from '@tiptap/pm/state';
import { Decoration, DecorationSet } from '@tiptap/pm/view';
import classNames from 'classnames';
import { difference } from 'lodash';
import { MovedReview } from '../../../../generated/api/data/saveContentDraft';
import {
  InlineReview,
  Kind,
} from '../../../../generated/entity/feed/inlineReview';
import { ARTICLE_MARK } from './ArticlePage.styles';
import { createIcon } from './icon.utils';
import {
  createAnchor,
  getReplacementMarks,
  locateAnchor,
  mapRange,
  TextRange,
} from './reviewAnchor.utils';
import {
  addsBlocks,
  getBlocksPlace,
  NEW_BLOCK_ID,
} from './suggestedBlocks.utils';
import { TypedChange } from './typedChange.utils';
import { isUnsent } from './unsentSuggestions.utils';

export interface ReviewMarksInput {
  /** The open comments and suggestions to show in the text. */
  reviews: InlineReview[];
  selectedId?: string;
  /** Leaves the text without marks, while every one keeps its place. */
  isHidden: boolean;
  /** Whether accept and reject appear beside each change; one never sent can always be dropped. */
  canDecide: boolean;
  /** The words a new comment or suggestion is being written about. */
  composing?: TextRange;
  /** Where each suggested block is drawn. */
  hosts: ReadonlyMap<string, HTMLElement>;
}

/** Stands for the suggestion being typed, which the server does not know yet. */
export const TYPING_ID = 'typing';

interface ReviewMarksState extends ReviewMarksInput {
  /** The suggestion being typed. */
  typing?: TypedChange;
  /** Suggestions that are in the text already, while the server still has to store that. */
  applied: ReadonlySet<string>;
  /** Where each one is now. One whose words were deleted has no place and only keeps its card. */
  ranges: ReadonlyMap<string, TextRange>;
}

export interface ReviewMarksOptions {
  acceptLabel: string;
  rejectLabel: string;
  onSelect: (id: string) => void;
  onAccept: (id: string) => void;
  onReject: (id: string) => void;
}

const CHECK_PATH = 'M20 6 9 17l-5-5';
const CROSS_PATH = 'M18 6 6 18M6 6l12 12';

export const reviewMarksKey = new PluginKey<ReviewMarksState>('articleReviews');

const getIds = (reviews: InlineReview[]) => reviews.map(({ id }) => id);

const mapTyping = (
  typing: TypedChange,
  { mapping }: Transaction
): TypedChange | undefined => {
  const range = mapRange(typing, mapping);

  return range && { ...range, replacement: typing.replacement };
};

/** Whether an edit is a change of what is being typed, and not one it only has to move with. */
export const isTypedInput = (transaction: Transaction): boolean =>
  'typing' in (transaction.getMeta(reviewMarksKey) ?? {});

/** Moves every place along with an edit, and looks for the words of those that have none. */
const placeReviews = (
  {
    reviews,
    ranges,
    typing,
  }: Pick<ReviewMarksState, 'ranges' | 'reviews' | 'typing'>,
  transaction: Transaction
): Map<string, TextRange> => {
  const placed = new Map<string, TextRange>();
  reviews.forEach(({ id, anchor }) => {
    const known = ranges.get(id);
    const range =
      (known && mapRange(known, transaction.mapping)) ??
      locateAnchor(transaction.doc, anchor);
    if (range) {
      placed.set(id, range);
    }
  });
  if (typing) {
    placed.set(TYPING_ID, { from: typing.from, to: typing.to });
  }

  return placed;
};

/** Takes the marks of accepted suggestions off their words, or shows them again after a refusal. */
export const markApplied = (
  { state, view }: Editor,
  ids: string[],
  isApplied: boolean
) => {
  const applied = new Set(reviewMarksKey.getState(state)?.applied);
  ids.forEach((id) => (isApplied ? applied.add(id) : applied.delete(id)));
  view.dispatch(state.tr.setMeta(reviewMarksKey, { applied }));
};

/** The new place of every open comment and suggestion that its stored one no longer leads to. */
export const getMovedReviews = (state: EditorState): MovedReview[] => {
  const marks = reviewMarksKey.getState(state);

  const stored = (marks?.reviews ?? []).filter(
    ({ id }) => id !== NEW_BLOCK_ID && !isUnsent(id)
  );

  return stored.flatMap(({ id, anchor }) => {
    const range = marks?.ranges.get(id);
    const found = locateAnchor(state.doc, anchor);
    const isFound = found?.from === range?.from && found?.to === range?.to;

    return range && !isFound
      ? [{ id, anchor: createAnchor(state.doc, range) }]
      : [];
  });
};

const createButton = (
  label: string,
  className: string,
  path: string,
  onPress: () => void
): HTMLButtonElement => {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = className;
  button.setAttribute('aria-label', label);
  button.append(createIcon(path, 15));
  // The editor would otherwise move the cursor first and drop the click.
  button.addEventListener('mousedown', (event) => event.preventDefault());
  button.addEventListener('click', (event) => {
    event.stopPropagation();
    onPress();
  });

  return button;
};

type ShownSuggestion = Pick<InlineReview, 'id' | 'replacement'>;

const createAdded = (
  { id, replacement = '' }: ShownSuggestion,
  isSelected: boolean,
  isCode: boolean
): HTMLElement => {
  const added = document.createElement('ins');
  added.contentEditable = 'false';
  added.className = classNames(ARTICLE_MARK.added, {
    [ARTICLE_MARK.addedCode]: isCode,
    [ARTICLE_MARK.selected]: isSelected,
  });
  added.dataset.review = id;
  added.textContent = replacement;

  return added;
};

const createDecide = (
  id: string,
  canAccept: boolean,
  options: ReviewMarksOptions
): HTMLElement => {
  const decide = document.createElement('span');
  decide.contentEditable = 'false';
  decide.className = ARTICLE_MARK.decide;
  if (canAccept) {
    decide.append(
      createButton(options.acceptLabel, ARTICLE_MARK.accept, CHECK_PATH, () =>
        options.onAccept(id)
      )
    );
  }
  decide.append(
    createButton(options.rejectLabel, ARTICLE_MARK.reject, CROSS_PATH, () =>
      options.onReject(id)
    )
  );

  return decide;
};

const decorateSuggestion = (
  doc: DocumentNode,
  review: ShownSuggestion,
  { from, to }: TextRange,
  { selectedId, canDecide }: Pick<ReviewMarksState, 'canDecide' | 'selectedId'>,
  options: ReviewMarksOptions
): Decoration[] => {
  const isSelected = review.id === selectedId;
  const isCode = getReplacementMarks(doc, { from, to }).some(
    ({ type }) => type.name === 'code'
  );
  const removed = isSelected
    ? `${ARTICLE_MARK.removed} ${ARTICLE_MARK.selected}`
    : ARTICLE_MARK.removed;

  return [
    Decoration.inline(from, to, {
      class: removed,
      'data-review': review.id,
      nodeName: 'del',
    }),
    // Before the cursor, which then stands after the words that are being typed.
    ...(review.replacement
      ? [
          Decoration.widget(to, () => createAdded(review, isSelected, isCode), {
            key: `${review.id}-${isSelected}-${isCode}-${review.replacement}`,
            side: -1,
            // Outside code or bold text, whose look the added words do not take.
            marks: [],
            ignoreSelection: true,
          }),
        ]
      : []),
    ...(canDecide || isUnsent(review.id)
      ? [
          Decoration.widget(
            to,
            () => createDecide(review.id, canDecide, options),
            {
              key: `${review.id}-decide-${canDecide}`,
              side: 1,
              marks: [],
              ignoreSelection: true,
            }
          ),
        ]
      : []),
  ];
};

const decorateBlocks = (
  doc: DocumentNode,
  id: string,
  { from }: TextRange,
  host?: HTMLElement
): Decoration[] =>
  host
    ? [
        Decoration.widget(getBlocksPlace(doc, from).to, host, {
          key: `${id}-blocks`,
          side: -1,
          ignoreSelection: true,
          // What is written or pressed inside it is not for the article's own editor.
          stopEvent: () => true,
        }),
      ]
    : [];

const decorate = (
  doc: DocumentNode,
  { reviews, typing, ...state }: ReviewMarksState,
  options: ReviewMarksOptions
): DecorationSet =>
  DecorationSet.create(doc, [
    ...(state.composing
      ? [
          Decoration.inline(state.composing.from, state.composing.to, {
            class: ARTICLE_MARK.composing,
          }),
        ]
      : []),
    ...(typing && !state.isHidden
      ? decorateSuggestion(
          doc,
          { id: TYPING_ID, replacement: typing.replacement },
          typing,
          { ...state, selectedId: TYPING_ID },
          options
        )
      : []),
    ...(state.isHidden ? [] : reviews).flatMap((review) => {
      const range = state.ranges.get(review.id);
      if (!range || state.applied.has(review.id)) {
        return [];
      }
      if (addsBlocks(review)) {
        return decorateBlocks(
          doc,
          review.id,
          range,
          state.hosts.get(review.id)
        );
      }
      if (review.kind === Kind.Suggestion) {
        return decorateSuggestion(doc, review, range, state, options);
      }

      return [
        Decoration.inline(range.from, range.to, {
          class:
            review.id === state.selectedId
              ? ARTICLE_MARK.commentSelected
              : ARTICLE_MARK.comment,
          'data-review': review.id,
        }),
      ];
    }),
  ]);

/**
 * Shows open comments and suggestions in the text. They are drawn over it and never become part of
 * it, so the approved text, its Markdown and what agents read stay clean.
 */
export const ReviewMarks = Extension.create<ReviewMarksOptions>({
  name: 'reviewMarks',

  addProseMirrorPlugins() {
    const { options } = this;

    return [
      new Plugin<ReviewMarksState>({
        key: reviewMarksKey,
        state: {
          init: () => ({
            reviews: [],
            isHidden: false,
            canDecide: false,
            hosts: new Map(),
            applied: new Set(),
            ranges: new Map(),
          }),
          apply: (transaction, previous) => {
            const input: Partial<ReviewMarksState> | undefined =
              transaction.getMeta(reviewMarksKey);
            if (!input && !transaction.docChanged) {
              return previous;
            }
            // Ranges in the input are for the new text; older ones have to move with the edit.
            const moved = {
              ...previous,
              composing:
                previous.composing &&
                mapRange(previous.composing, transaction.mapping),
              typing:
                previous.typing && mapTyping(previous.typing, transaction),
            };
            const next = { ...moved, ...input };

            return {
              ...next,
              // One that is stored is no longer open. Undone later, it has to show again. One that
              // was only just sent is not among the open ones yet.
              applied: new Set(
                difference(
                  [...next.applied],
                  difference(getIds(previous.reviews), getIds(next.reviews))
                )
              ),
              ranges: placeReviews(next, transaction),
            };
          },
        },
        props: {
          decorations: (state) => {
            const marks = reviewMarksKey.getState(state);

            return marks && decorate(state.doc, marks, options);
          },
          handleClick: (_view, _position, event) => {
            const mark = (event.target as HTMLElement).closest<HTMLElement>(
              '[data-review]'
            );
            if (mark?.dataset.review) {
              options.onSelect(mark.dataset.review);
            }

            // The cursor still goes where the person clicked.
            return false;
          },
        },
      }),
    ];
  },
});
