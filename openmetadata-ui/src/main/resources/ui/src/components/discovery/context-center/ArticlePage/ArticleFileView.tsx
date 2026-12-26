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

import { NodeViewProps, NodeViewWrapper } from '@tiptap/react';
import { FC, useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { CatalogPickerContext } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogPicker.context';
import FileNodeView from '../../../BlockEditor/Extensions/File/FileNodeView';
import { useEntityAttachment } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { ARTICLE_FRAME } from './ArticlePage.styles';

/** An image in a frame with its description, which is all an agent gets of it. */
const ArticleFileView: FC<NodeViewProps> = (props) => {
  const { t } = useTranslation();
  const { allowImageUpload } = useEntityAttachment();
  // Someone who suggests has an editor too, but cannot change what is in the text.
  const { canPick } = useContext(CatalogPickerContext);
  const { node, updateAttributes } = props;

  return node.attrs.isImage ? (
    <NodeViewWrapper className={ARTICLE_FRAME.image}>
      <div className={ARTICLE_FRAME.imageArea}>
        <FileNodeView
          {...props}
          emptyContent={
            <span className={ARTICLE_FRAME.imagePrompt}>
              {allowImageUpload
                ? t('message.drop-an-image')
                : t('message.add-an-image')}
            </span>
          }
        />
      </div>
      <input
        aria-label={t('label.description')}
        className={ARTICLE_FRAME.imageDescription}
        placeholder={t('message.describe-the-image')}
        readOnly={!canPick}
        value={node.attrs.alt ?? ''}
        onChange={(event) =>
          updateAttributes({ alt: event.target.value || null })
        }
      />
    </NodeViewWrapper>
  ) : (
    <FileNodeView {...props} />
  );
};

export default ArticleFileView;
