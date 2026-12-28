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

const isScrollable = ({ scrollHeight, clientHeight }: HTMLElement) =>
  scrollHeight > clientHeight;

/** Brings the words of a comment or suggestion to a third from the top of what scrolls the text. */
export const scrollToReview = (text: HTMLElement, id: string): void => {
  const words = text.querySelector(`[data-review="${CSS.escape(id)}"]`);
  let frame = text.parentElement;
  while (
    frame &&
    !(isScrollable(frame) && getComputedStyle(frame).overflowY === 'auto')
  ) {
    frame = frame.parentElement;
  }
  if (words && frame) {
    const distance =
      words.getBoundingClientRect().top - frame.getBoundingClientRect().top;
    frame.scrollTop += distance - frame.clientHeight / 3;
  }
};
