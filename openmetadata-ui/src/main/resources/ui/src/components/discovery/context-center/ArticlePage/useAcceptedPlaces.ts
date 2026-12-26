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
import type { Editor, EditorEvents } from '@tiptap/core';
import type { Fragment } from '@tiptap/pm/model';
import type { Mapping } from '@tiptap/pm/transform';
import { useEffect, useMemo, useRef } from 'react';
import { mapRange, TextRange } from './reviewAnchor.utils';

type FollowedEdit = Pick<
  EditorEvents['transaction'],
  'appendedTransactions' | 'transaction'
>;

/** A place in the text; without a range, the words that were there have been deleted. */
export interface AcceptedPlace {
  range?: TextRange;
  /** What stood there before, with its formats, links and images. */
  removed?: Fragment;
}

type PlacesCopy = Array<[id: string, place?: AcceptedPlace]>;

/** Tiptap sets it when it loads text, which takes every place in the old one away. */
const LOADS_TEXT = 'preventUpdate';

/**
 * Where the words of accepted suggestions are, followed through every later edit. The same words
 * may stand elsewhere, so undoing by looking for them could change text nobody suggested about.
 */
export const useAcceptedPlaces = (editor: Editor | null) => {
  const places = useRef(new Map<string, AcceptedPlace>());

  useEffect(() => {
    const follow = ({ transaction, appendedTransactions }: FollowedEdit) => {
      if (transaction.getMeta(LOADS_TEXT)) {
        places.current.clear();
      }
      [transaction, ...appendedTransactions]
        .filter(({ docChanged }) => docChanged)
        .forEach(({ mapping }) =>
          places.current.forEach((place) => {
            place.range = place.range && mapRange(place.range, mapping);
          })
        );
    };
    editor?.on('transaction', follow);

    return () => {
      editor?.off('transaction', follow);
      places.current.clear();
    };
  }, [editor]);

  return useMemo(
    () => ({
      /** Unset when the place is not known, because the text was loaded again since. */
      get: (id: string) => places.current.get(id),
      add: (id: string, place: AcceptedPlace) => places.current.set(id, place),
      remove: (ids: string[]) => ids.forEach((id) => places.current.delete(id)),
      /** What is known now, to be put back if the change that follows is refused. */
      copy: (ids: string[]): PlacesCopy =>
        ids.map((id) => {
          const place = places.current.get(id);

          return [id, place && { ...place }];
        }),
      /** `mapping` leads from the text of the copy to the text of now. */
      putBack: (copy: PlacesCopy, mapping: Mapping) =>
        copy
          // One that is gone went with the text it was in, when another was loaded.
          .filter(([id]) => places.current.has(id))
          .forEach(([id, place]) => {
            if (place) {
              const range = place.range && mapRange(place.range, mapping);
              places.current.set(id, { ...place, range });
            } else {
              places.current.delete(id);
            }
          }),
    }),
    []
  );
};
