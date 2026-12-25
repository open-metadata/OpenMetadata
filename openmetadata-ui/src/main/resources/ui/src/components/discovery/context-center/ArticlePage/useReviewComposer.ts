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

import type { Editor } from '@tiptap/core';
import { AxiosError } from 'axios';
import { useCallback, useState } from 'react';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  Anchor,
  InlineReview,
} from '../../../../generated/entity/feed/inlineReview';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ComposeKind } from './ArticlePage.types';
import { createAnchor, TextRange } from './reviewAnchor.utils';

interface Composing {
  kind: ComposeKind;
  anchor: Anchor;
  /** Unset for a comment on the whole article. */
  range?: TextRange;
}

const WHOLE_ARTICLE: Anchor = { quote: '' };

/** The comment or suggestion being written, and the words it is about. */
export const useReviewComposer = (
  editor: Editor | null,
  add: (request: CreateInlineReview) => Promise<InlineReview>,
  askAgent: (comment: InlineReview) => Promise<void>
) => {
  const [composing, setComposing] = useState<Composing>();

  const start = useCallback(
    (kind: ComposeKind, range: TextRange) => {
      if (editor) {
        setComposing({
          kind,
          range,
          anchor: createAnchor(editor.state.doc, range),
        });
      }
    },
    [editor]
  );

  const startOnArticle = useCallback(
    (kind: 'ask' | 'comment') => setComposing({ kind, anchor: WHOLE_ARTICLE }),
    []
  );

  const cancel = useCallback(() => setComposing(undefined), []);

  const submit = useCallback(
    async (request: CreateInlineReview) => {
      try {
        const created = await add(request);
        setComposing(undefined);
        if (composing?.kind === 'ask') {
          void askAgent(created);
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [add, askAgent, composing?.kind]
  );

  return { composing, start, startOnArticle, cancel, submit };
};
