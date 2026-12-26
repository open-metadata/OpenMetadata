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
import { Fragment, Node } from '@tiptap/pm/model';
import { AxiosError } from 'axios';
import { differenceWith, isEqual } from 'lodash';
import { useEffect, useMemo, useRef, useState } from 'react';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import { InlineReview } from '../../../../generated/entity/feed/inlineReview';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { findNewReviews } from './newReviews.utils';
import { createMarkdownReader } from './readMarkdown.utils';
import { replaceDocument } from './replaceDocument.utils';
import { getBlocksMarkup, getReviewMarkup } from './reviewMarkup.utils';
import { reviewMarksKey } from './reviewMarks';
import { addsBlocks, readBlocks } from './suggestedBlocks.utils';
import { keepWidths } from './tableChanges.utils';
import { useCatalogNames } from './useCatalogNames';
import { useEditorDocument } from './useEditorDocument';
import { createMarkdownWriter, MarkdownNote } from './writeMarkdown.utils';

interface MarkdownSourceInput {
  editor: Editor;
  frontMatter: string;
  /** The open comments and suggestions. */
  reviews: InlineReview[];
  onAddReview: (request: CreateInlineReview) => Promise<unknown>;
}

const getImages = (doc: Node) => {
  const images = new Map<string, Record<string, string>>();
  doc.descendants(({ type, attrs }) => {
    if (type.name === 'fileAttachment' && attrs.url) {
      images.set(attrs.url, {
        'data-filename': attrs.fileName ?? '',
        'data-mimetype': attrs.mimeType ?? '',
        ...(attrs.fileSize && { 'data-filesize': String(attrs.fileSize) }),
      });
    }
  });

  return images;
};

const getNotes = (
  editor: Editor,
  reviews: InlineReview[],
  write: ReturnType<typeof createMarkdownWriter>
): MarkdownNote[] => {
  const ranges = reviewMarksKey.getState(editor.state)?.ranges;

  return reviews.flatMap((review) => {
    const range = ranges?.get(review.id);
    if (range && addsBlocks(review)) {
      const blocks = editor.schema.topNodeType.create(
        null,
        readBlocks(editor.schema, review.replacement)
      );

      return [
        {
          ...range,
          before: '',
          after: getBlocksMarkup(write(blocks)),
          isBlock: true,
        },
      ];
    }
    const [before, after] = getReviewMarkup(
      review,
      getEntityName(review.author),
      range?.from !== range?.to
    );

    return range ? [{ ...range, before, after }] : [];
  });
};

/** The article's working text as Markdown. Edits here change the article, and the other way round. */
export const useMarkdownSource = ({
  editor,
  frontMatter,
  reviews,
  onAddReview,
}: MarkdownSourceInput) => {
  const doc = useEditorDocument(editor);
  /** What the person typed, kept as typed until they leave the box. */
  const [typed, setTyped] = useState<string>();
  const writtenRef = useRef('');
  /** What was stored of an attempt that failed in part, so that it is not stored twice. */
  const storedRef = useRef<CreateInlineReview[]>([]);
  // Suggested blocks show items too, whose names the Markdown needs as well.
  const docWithSuggested = useMemo(() => {
    const suggested = reviews
      .filter(addsBlocks)
      .flatMap(({ replacement }) => readBlocks(editor.schema, replacement));

    return doc.copy(doc.content.append(Fragment.from(suggested)));
  }, [doc, editor.schema, reviews]);
  const { names, isUnknown, lookUp } = useCatalogNames(docWithSuggested);

  const context = useMemo(
    () => ({ schema: editor.schema, names, images: getImages(doc) }),
    // The images only change with the text that is being written here.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [editor.schema, names]
  );
  const read = useMemo(() => createMarkdownReader(context), [context]);
  const write = useMemo(() => createMarkdownWriter(context), [context]);

  const written = useMemo(
    () =>
      typed === undefined
        ? frontMatter + write(doc, getNotes(editor, reviews, write))
        : writtenRef.current,
    [doc, editor, frontMatter, reviews, typed, write]
  );
  writtenRef.current = written;
  const source = typed ?? written;
  const result = useMemo(() => read(source), [read, source]);
  const { missing } = result;

  useEffect(() => lookUp(missing));

  const hadMissingRef = useRef(false);
  /** Reading alone never changes the article, also when a name it lacks turns up. */
  const hasWrittenRef = useRef(false);
  useEffect(() => {
    // A name was found, so what stood there as text can become its block.
    if (hadMissingRef.current && hasWrittenRef.current && editor.isEditable) {
      replaceDocument(editor, keepWidths(editor.state.doc, read(source).doc));
    }
    hadMissingRef.current = missing.length > 0;
    // Only when names were found; typing applies its own text.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [names]);
  useEffect(() => {
    hadMissingRef.current = missing.length > 0;
  }, [missing]);

  const change = (next: string) => {
    hasWrittenRef.current = true;
    setTyped(next);
    replaceDocument(editor, keepWidths(editor.state.doc, read(next).doc));
  };

  const finish = async () => {
    if (typed === undefined) {
      return;
    }
    const added = findNewReviews(
      typed,
      writtenRef.current,
      (text) => read(text).doc
    );
    const results = await Promise.allSettled(
      differenceWith(added, storedRef.current, isEqual).map(async (request) => {
        await onAddReview(request);
        storedRef.current.push(request);
      })
    );
    const failed = results.find(({ status }) => status === 'rejected');
    if (failed) {
      showErrorToast((failed as PromiseRejectedResult).reason as AxiosError);
    } else {
      storedRef.current = [];
      setTyped(undefined);
    }
  };

  return {
    source,
    errors: result.errors.filter(
      ({ problem, name }) => problem !== 'not-in-catalog' || isUnknown(name)
    ),
    change,
    finish,
  };
};
