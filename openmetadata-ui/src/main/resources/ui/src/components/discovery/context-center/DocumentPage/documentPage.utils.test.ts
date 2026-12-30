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

import { ProcessingStatus } from '../../../../generated/entity/data/contextFile';
import { MAX_PREVIEW_TEXT_CHARS } from '../../../common/FilePreviewer/FilePreviewer.constants';
import {
  DocumentPageState,
  findPassageRange,
  getDocumentPageState,
  getMarkedText,
  stepZoom,
} from './documentPage.utils';

describe('documentPage.utils', () => {
  it.each([
    [1, 1, 1.1],
    [1, -1, 0.9],
    [1.6, 1, 1.6],
    [0.6, -1, 0.6],
  ] as const)('steps the zoom from %s by %s to %s', (zoom, direction, next) => {
    expect(stepZoom(zoom, direction)).toBe(next);
  });

  it.each([
    [ProcessingStatus.Processed, false, DocumentPageState.Processed],
    [ProcessingStatus.Processed, true, DocumentPageState.NotProcessed],
    [ProcessingStatus.Analyzing, false, DocumentPageState.Processing],
    [ProcessingStatus.Failed, false, DocumentPageState.Failed],
    [ProcessingStatus.Unsupported, false, DocumentPageState.Unsupported],
    [undefined, false, DocumentPageState.NotProcessed],
  ])(
    'a file with status %s and never extracted %s is %s',
    (processingStatus, neverExtracted, state) => {
      expect(getDocumentPageState({ neverExtracted, processingStatus })).toBe(
        state
      );
    }
  );

  describe('findPassageRange', () => {
    it('finds a passage whatever the line breaks in the text', () => {
      const text = 'Intro.\nLate   fees\napply (after) 90 days. End.';
      const range = findPassageRange(text, 'Late fees apply (after) 90 days.');

      expect(text.slice(range?.start, range?.end)).toBe(
        'Late   fees\napply (after) 90 days.'
      );
    });

    it('marks through to the end of a passage whose middle differs', () => {
      const text = 'a b c d e f g h IMAGE i j k l m n o p rest';
      const range = findPassageRange(text, 'a b c d e f g h i j k l m n o p');

      expect(text.slice(range?.start, range?.end)).toBe(
        'a b c d e f g h IMAGE i j k l m n o p'
      );
    });

    it.each(['not in there', ''])('finds nothing for "%s"', (passage) => {
      expect(findPassageRange('Some text', passage)).toBeUndefined();
    });
  });

  describe('getMarkedText', () => {
    it('cuts the text around the passage', () => {
      expect(getMarkedText('one two three', { start: 4, end: 7 })).toEqual({
        before: 'one ',
        marked: 'two',
        after: ' three',
        isTruncated: false,
        isLeadTruncated: false,
      });
    });

    it('caps a very long text but always reaches the passage', () => {
      const text = 'x'.repeat(MAX_PREVIEW_TEXT_CHARS + 100);
      const range = {
        start: MAX_PREVIEW_TEXT_CHARS + 10,
        end: MAX_PREVIEW_TEXT_CHARS + 20,
      };

      // No passage: the whole preview is capped at MAX_PREVIEW_TEXT_CHARS from the start.
      const noRange = getMarkedText(text);

      expect(noRange).toEqual({
        before: '',
        marked: '',
        after: text.slice(0, MAX_PREVIEW_TEXT_CHARS),
        isTruncated: true,
        isLeadTruncated: false,
      });
      expect(noRange.after).toHaveLength(MAX_PREVIEW_TEXT_CHARS);

      // Passage beyond the cap: before is capped, the passage is still reached.
      const result = getMarkedText(text, range);

      expect(result).toEqual({
        before: text.slice(10, MAX_PREVIEW_TEXT_CHARS + 10),
        marked: 'xxxxxxxxxx',
        after: '',
        isTruncated: true,
        isLeadTruncated: true,
      });
      expect(result.before).toHaveLength(MAX_PREVIEW_TEXT_CHARS);
    });

    it('caps before when the passage is near the end of a very long file', () => {
      const text = 'x'.repeat(1_000_000);
      const range = { start: 900_000, end: 900_100 };

      const result = getMarkedText(text, range);

      expect(result.before).toHaveLength(MAX_PREVIEW_TEXT_CHARS);
      expect(result.before).toBe(
        text.slice(900_000 - MAX_PREVIEW_TEXT_CHARS, 900_000)
      );
      expect(result.marked).toBe(text.slice(900_000, 900_100));
      expect(result.after).toBe('');
      expect(result.isLeadTruncated).toBe(true);
      expect(result.isTruncated).toBe(true);
      // The rendered text never grows past the cap plus the passage itself.
      expect(
        result.before.length + result.marked.length + result.after.length
      ).toBeLessThanOrEqual(MAX_PREVIEW_TEXT_CHARS + (range.end - range.start));
    });

    it('signals lead truncation when the passage ends at the very end of the file', () => {
      // Passage ends exactly at the file's end: no trailing text, so isTruncated is
      // false, yet a huge prefix is cut and must still be signalled.
      const text = 'x'.repeat(1_000_000);
      const range = { start: 900_000, end: 1_000_000 };

      const result = getMarkedText(text, range);

      expect(result.before).toHaveLength(MAX_PREVIEW_TEXT_CHARS);
      expect(result.after).toBe('');
      expect(result.isTruncated).toBe(false);
      expect(result.isLeadTruncated).toBe(true);
    });

    it.each([
      [1_000, false],
      [MAX_PREVIEW_TEXT_CHARS, false],
      [MAX_PREVIEW_TEXT_CHARS + 1, true],
      [MAX_PREVIEW_TEXT_CHARS * 2, true],
    ])(
      'when the passage starts at %s, lead truncation is %s',
      (start, expected) => {
        const text = 'x'.repeat(MAX_PREVIEW_TEXT_CHARS * 3);

        expect(
          getMarkedText(text, { start, end: start + 100 }).isLeadTruncated
        ).toBe(expected);
      }
    );
  });
});
