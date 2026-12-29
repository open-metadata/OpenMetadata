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

import { FC } from 'react';
import '../../../../BlockEditor/block-editor.less';
import { MarkedText } from '../../../context-center/ArticlePage/documentDiff.utils';
import MarkedTextEditor from '../../../context-center/ArticlePage/MarkedTextEditor';
import { getReadingExtensions } from './TextChange.utils';

const ComparedChangeText: FC<{ text: MarkedText }> = ({ text }) => (
  <div className="block-editor-wrapper rich-text-editor-container tw:text-sm tw:break-words tw:text-secondary tw:[&_del+ins]:ms-[0.25em]">
    <MarkedTextEditor
      attributes={{ class: 'om-block-editor', role: 'presentation' }}
      className="markdown-parser"
      extensions={getReadingExtensions()}
      text={text}
    />
  </div>
);

export default ComparedChangeText;
