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
import { EditorContent } from '@tiptap/react';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { EDITOR_OPTIONS } from '../../../../constants/BlockEditor.constants';
import { useCustomEditor } from '../../../BlockEditor/hooks/useCustomEditor';
import { getArticleExtensions } from './articleExtensions';
import { ARTICLE_BODY } from './ArticlePage.styles';
import { DocumentComparison } from './documentDiff.utils';
import { VersionMarks } from './versionMarks';

interface ComparedTextProps {
  comparison: DocumentComparison;
  /** What the text is called for assistive technology. */
  label: string;
  'data-testid': string;
}

/** A text to read, with what is different from another one marked in it. */
const ComparedText: FC<ComparedTextProps> = ({
  comparison,
  label,
  'data-testid': testId,
}) => {
  const { t } = useTranslation();
  const editor = useCustomEditor({
    ...EDITOR_OPTIONS,
    content: comparison.doc.toJSON(),
    editable: false,
    extensions: [
      ...getArticleExtensions(t),
      VersionMarks.configure({ changes: comparison.changes }),
    ],
    editorProps: {
      attributes: {
        class: ARTICLE_BODY,
        'aria-label': label,
        'data-mode': 'viewing',
      },
    },
  });

  return <EditorContent data-testid={testId} editor={editor} />;
};

export default ComparedText;
