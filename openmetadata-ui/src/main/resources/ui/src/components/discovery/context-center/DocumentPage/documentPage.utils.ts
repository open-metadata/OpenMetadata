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
import {
  ContextFile,
  ProcessingStatus,
} from '../../../../generated/entity/data/contextFile';
import { MAX_PREVIEW_TEXT_CHARS } from '../../../common/FilePreviewer/FilePreviewer.constants';

export const ZOOM_MIN = 0.6;
export const ZOOM_MAX = 1.6;
const ZOOM_STEP = 0.1;

/** Moves the zoom one step in or out, kept within what stays readable. */
export const stepZoom = (zoom: number, direction: 1 | -1): number => {
  const next = Math.round((zoom + direction * ZOOM_STEP) * 10) / 10;

  return Math.min(ZOOM_MAX, Math.max(ZOOM_MIN, next));
};

/** What a file's own page tells the person about its processing. */
export enum DocumentPageState {
  Processed = 'processed',
  NotProcessed = 'notProcessed',
  Processing = 'processing',
  Failed = 'failed',
  Unsupported = 'unsupported',
}

const STATE_BY_STATUS: Record<ProcessingStatus, DocumentPageState> = {
  [ProcessingStatus.Uploaded]: DocumentPageState.Processing,
  [ProcessingStatus.Analyzing]: DocumentPageState.Processing,
  [ProcessingStatus.ExtractingContext]: DocumentPageState.Processing,
  [ProcessingStatus.Processed]: DocumentPageState.Processed,
  [ProcessingStatus.Failed]: DocumentPageState.Failed,
  [ProcessingStatus.Unsupported]: DocumentPageState.Unsupported,
};

export const getDocumentPageState = ({
  neverExtracted,
  processingStatus,
}: Pick<
  ContextFile,
  'neverExtracted' | 'processingStatus'
>): DocumentPageState => {
  const state = processingStatus && STATE_BY_STATUS[processingStatus];

  return neverExtracted || !state ? DocumentPageState.NotProcessed : state;
};

export interface TextRange {
  start: number;
  end: number;
}

// Enough words to place a passage, few enough that a long blob the server left out rarely splits them.
const ANCHOR_WORDS = 8;

const toAnchor = (words: string[]): RegExp =>
  new RegExp(
    words
      .map((word) => word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
      .join('\\s+'),
    'g'
  );

/**
 * Where a passage the server returned sits in the file's text. The server joins a passage's words
 * with single spaces, so its first and last words are matched whatever the spacing between them.
 */
export const findPassageRange = (
  text: string,
  passage: string
): TextRange | undefined => {
  const words = passage.split(/\s+/).filter(Boolean);
  const head =
    words.length > 0 ? toAnchor(words.slice(0, ANCHOR_WORDS)).exec(text) : null;
  let range: TextRange | undefined;
  if (head) {
    const tail = toAnchor(words.slice(-ANCHOR_WORDS));
    tail.lastIndex = head.index;
    const last = tail.exec(text);
    range = {
      start: head.index,
      end: last ? last.index + last[0].length : head.index + head[0].length,
    };
  }

  return range;
};

export interface MarkedText {
  before: string;
  marked: string;
  after: string;
  isTruncated: boolean;
  isLeadTruncated: boolean;
}

/** The text cut around its marked passage, capped so that a very long file cannot freeze the page. */
export const getMarkedText = (text: string, range?: TextRange): MarkedText => {
  const start = range?.start ?? 0;
  const end = range?.end ?? 0;
  const limit = Math.max(MAX_PREVIEW_TEXT_CHARS, end);
  const beforeStart = Math.max(0, start - MAX_PREVIEW_TEXT_CHARS);

  return {
    before: text.slice(beforeStart, start),
    marked: text.slice(start, end),
    after: text.slice(end, limit),
    isTruncated: text.length > limit,
    isLeadTruncated: beforeStart > 0,
  };
};
