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
      });
    });

    it('caps a very long text but always reaches the passage', () => {
      const text = 'x'.repeat(MAX_PREVIEW_TEXT_CHARS + 100);
      const range = {
        start: MAX_PREVIEW_TEXT_CHARS + 10,
        end: MAX_PREVIEW_TEXT_CHARS + 20,
      };

      expect(getMarkedText(text).after).toHaveLength(MAX_PREVIEW_TEXT_CHARS);
      expect(getMarkedText(text, range)).toMatchObject({
        marked: 'xxxxxxxxxx',
        after: '',
        isTruncated: true,
      });
    });
  });
});
