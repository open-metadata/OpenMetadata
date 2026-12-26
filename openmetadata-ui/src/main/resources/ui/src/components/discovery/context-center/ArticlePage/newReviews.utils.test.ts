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
import { getSchema } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { Kind } from '../../../../generated/entity/feed/inlineReview';
import { findNewReviews } from './newReviews.utils';
import { removeReviewMarkup } from './reviewMarkup.utils';

const schema = getSchema([StarterKit]);
/** Reads each line as a paragraph, which is all these texts have. */
const read = (source: string) =>
  schema.node(
    'doc',
    null,
    removeReviewMarkup(source)
      .split('\n')
      .map((line) =>
        schema.node('paragraph', null, line ? schema.text(line) : [])
      )
  );
const BEFORE = 'Refunds take five days.';

describe('findNewReviews', () => {
  it('reads a suggestion about the words it stands on', () => {
    const [review, ...others] = findNewReviews(
      'Refunds take {--five--}{++three++} days.',
      BEFORE,
      read
    );

    expect(others).toHaveLength(0);
    expect(review).toMatchObject({
      kind: Kind.Suggestion,
      replacement: 'three',
      anchor: { quote: 'five' },
    });
  });

  it('reads a comment', () => {
    expect(
      findNewReviews(
        'Refunds take {==five==}{>>Is this right?<<} days.',
        BEFORE,
        read
      )
    ).toEqual([
      expect.objectContaining({
        kind: Kind.Comment,
        message: 'Is this right?',
        anchor: expect.objectContaining({ quote: 'five' }),
      }),
    ]);
  });

  it('leaves out what was there before, unless it is written once more', () => {
    const old = '{--five--}{++three++}';

    expect(
      findNewReviews(`Take ${old} days.`, `Take ${old} days.`, read)
    ).toEqual([]);
    expect(
      findNewReviews(`Take ${old} or ${old} days.`, `Take ${old} days.`, read)
    ).toHaveLength(1);
  });

  it('leaves out one that was there before when its words are edited', () => {
    const edits = [
      ['{--five--}{++three++}', '{--five days--}{++three++}'],
      ['{--five--}', '{--five days--}'],
      ['{==five==}{>>Ann: Sure?<<}', '{==five days==}{>>Ann: Sure?<<}'],
      ['{==five==}{>>Ann: Sure?<<}', '{==five==}{>>Ann: Really sure?<<}'],
    ];

    expect(
      edits.flatMap(([before, now]) =>
        findNewReviews(`Take ${now}.`, `Take ${before}.`, read)
      )
    ).toEqual([]);
  });

  it('keeps a new one written where another was taken out', () => {
    const now = [
      '{--days--}',
      '{--five--}{++two++}',
      '{==five==}{>>Is this right?<<}',
    ];
    const before = [
      '{--five--}',
      '{--five--}{++three++}',
      '{==five==}{>>Ann: Sure?<<}',
    ];

    expect(
      now.flatMap((markup, index) =>
        findNewReviews(`Take ${markup}.`, `Take ${before[index]}.`, read)
      )
    ).toHaveLength(3);
  });
});
