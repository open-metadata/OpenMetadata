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
import { FC } from 'react';
import CatalogItemCard from './CatalogItemCard';

const CatalogItemView: FC<NodeViewProps> = ({
  node,
  editor,
  updateAttributes,
}) => (
  <NodeViewWrapper data-type="catalog-item">
    <CatalogItemCard
      canPick={editor.isEditable}
      id={node.attrs.id}
      kind={node.attrs.kind}
      onPick={(id) => updateAttributes({ id })}
    />
  </NodeViewWrapper>
);

export default CatalogItemView;
