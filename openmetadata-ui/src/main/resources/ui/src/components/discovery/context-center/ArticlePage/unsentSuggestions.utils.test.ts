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

import { Kind } from '../../../../generated/entity/feed/inlineReview';
import {
  createUnsentSuggestions,
  isRefusedForGood,
} from './unsentSuggestions.utils';

const suggest = (quote: string) => ({
  kind: Kind.Suggestion,
  anchor: { quote },
  replacement: `${quote}!`,
});

describe('isRefusedForGood', () => {
  it.each([400, 403, 404, 413])('is so for %s', (status) =>
    expect(isRefusedForGood(status)).toBe(true)
  );

  it.each([undefined, 401, 408, 429, 500, 503])('is not so for %s', (status) =>
    expect(isRefusedForGood(status)).toBe(false)
  );
});

describe('createUnsentSuggestions', () => {
  beforeEach(() => localStorage.clear());

  it('has what was typed before the page closed ready to send', () => {
    createUnsentSuggestions('me', 'a1').setTyping(suggest('dob'));
    const reopened = createUnsentSuggestions('me', 'a1');
    reopened.finishWriting();

    expect(reopened.getFinished()).toEqual([suggest('dob')]);
  });

  it('keeps the block being written apart from what is typed and sent', () => {
    const unsent = createUnsentSuggestions('me', 'a1');
    unsent.setBlock(suggest('new block'));
    unsent.setTyping(suggest('dob'));
    unsent.finish(suggest('dob'));

    expect(unsent.getFinished()).toEqual([suggest('dob')]);

    unsent.finishWriting();

    expect(unsent.getFinished()).toEqual([
      suggest('dob'),
      suggest('new block'),
    ]);
  });

  it('forgets a suggestion once the server has it, and only that one', () => {
    const unsent = createUnsentSuggestions('me', 'a1');
    unsent.finish(suggest('dob'));
    unsent.finish(suggest('address'));
    unsent.remove(suggest('dob'));

    expect(unsent.getFinished()).toEqual([suggest('address')]);

    unsent.remove(suggest('address'));

    expect(localStorage).toHaveLength(0);
  });

  it('keeps articles and people apart', () => {
    createUnsentSuggestions('me', 'a1').finish(suggest('dob'));

    expect(createUnsentSuggestions('me', 'a2').getFinished()).toEqual([]);
    expect(createUnsentSuggestions('you', 'a1').getFinished()).toEqual([]);
  });
});
