/*
 *  Copyright 2024 Collate.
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

import { useEffect, useState } from 'react';
import { MAX_PREVIEW_TEXT_CHARS } from './FilePreviewer.constants';

/** The words of a text file, cut where a preview gets too long to draw. */
export const usePreviewText = (content: Blob) => {
  const [text, setText] = useState('');

  useEffect(() => {
    let active = true;
    content.text().then((fullText) => {
      if (active) {
        setText(fullText);
      }
    });

    return () => {
      active = false;
    };
  }, [content]);

  return {
    text: text.slice(0, MAX_PREVIEW_TEXT_CHARS),
    isTruncated: text.length > MAX_PREVIEW_TEXT_CHARS,
  };
};
