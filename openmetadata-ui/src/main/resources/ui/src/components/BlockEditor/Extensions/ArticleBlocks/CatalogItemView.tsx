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
import { FC, useContext, useEffect, useMemo, useState } from 'react';
import { EntityType } from '../../../../enums/entity.enum';
import { CATALOG_CARD } from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { findCatalogItems } from '../../../discovery/context-center/ArticlePage/catalogBlocks.utils';
import { CatalogOption } from './catalogItem.types';
import CatalogItemCard from './CatalogItemCard';
import CatalogItemPicker from './CatalogItemPicker';
import { CatalogPickerContext } from './catalogPicker.context';
import { hasAssetTypes } from './catalogSearch.utils';

const CatalogItemView: FC<NodeViewProps> = ({
  node,
  editor,
  getPos,
  updateAttributes,
}) => {
  const { kind, id, assetType } = node.attrs;
  const { canPick, linkedIds } = useContext(CatalogPickerContext);
  const storage = editor.storage.catalogItem;
  const [isPicking, setIsPicking] = useState(() => storage.isAdding);

  useEffect(() => {
    storage.isAdding = false;
  }, [storage]);

  const usedIds = useMemo(() => {
    const shown = isPicking ? findCatalogItems(editor.state.doc) : [];
    const ids = new Set([...shown.map((item) => item.id), ...linkedIds]);
    ids.delete(id);

    return [...ids];
  }, [editor, id, isPicking, linkedIds]);

  /**
   * Goes on writing in the line after the block, which is added when there is none. The block
   * itself is never left selected, since the next letter would then replace it.
   */
  const leave = () => {
    const at = getPos();
    if (at !== undefined) {
      const after = at + node.nodeSize;
      const chain = editor.chain();
      if (!editor.state.doc.nodeAt(after)?.isTextblock) {
        chain.insertContentAt(after, { type: 'paragraph' });
      }
      chain.focus(after + 1).run();
    }
  };

  const pick = (option: CatalogOption) => {
    const isTable = option.entityType === EntityType.TABLE;
    updateAttributes({
      id: option.id,
      assetType: hasAssetTypes(kind) && !isTable ? option.entityType : null,
    });
    setIsPicking(false);
    leave();
  };

  /** A block that never showed anything goes, and leaves the empty line it was added on. */
  const cancel = () => {
    const from = getPos();
    setIsPicking(false);
    if (id) {
      leave();
    } else if (from !== undefined) {
      editor
        .chain()
        .insertContentAt(
          { from, to: from + node.nodeSize },
          { type: 'paragraph' }
        )
        .focus(from + 1)
        .run();
    }
  };

  return (
    <NodeViewWrapper
      className={CATALOG_CARD.block}
      contentEditable={false}
      data-type="catalog-item">
      {isPicking && canPick ? (
        <CatalogItemPicker
          chosenId={id ?? undefined}
          kind={kind}
          usedIds={usedIds}
          onCancel={cancel}
          onClose={() => setIsPicking(false)}
          onPick={pick}
        />
      ) : (
        <CatalogItemCard
          canPick={canPick}
          item={{ kind, id, assetType }}
          onChoose={() => setIsPicking(true)}
        />
      )}
    </NodeViewWrapper>
  );
};

export default CatalogItemView;
