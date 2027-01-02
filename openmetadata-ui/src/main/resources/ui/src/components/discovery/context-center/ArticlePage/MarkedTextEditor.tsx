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

import type { Extensions } from '@tiptap/core';
import { EditorContent } from '@tiptap/react';
import { FC } from 'react';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import { useCustomEditor } from '../../../BlockEditor/hooks/useCustomEditor';
import { MarkedText } from './documentDiff.utils';
import { VersionMarks } from './versionMarks';

interface MarkedTextEditorProps {
  text: MarkedText;
  extensions: Extensions;
  attributes: Record<string, string>;
  className?: string;
  'data-testid'?: string;
}

const MarkedTextEditor: FC<MarkedTextEditorProps> = ({
  text,
  extensions,
  attributes,
  className,
  'data-testid': testId,
}) => {
  const editor = useCustomEditor(
    {
      ...EDITOR_OPTIONS,
      content: text.doc.toJSON(),
      editable: false,
      extensions: [
        ...extensions,
        VersionMarks.configure({ changes: text.changes }),
      ],
      editorProps: { attributes },
    },
    [text]
  );

  return (
    <EditorContent className={className} data-testid={testId} editor={editor} />
  );
};

export default MarkedTextEditor;
