/*
 *  Copyright 2023 Collate.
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
import { Copy01, Trash01 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useCallback, useEffect, useRef } from 'react';
import tippy, { Instance } from 'tippy.js';

import type { Editor } from '@tiptap/react';

import { NodeSelection } from '@tiptap/pm/state';
import { isUndefined } from 'lodash';
import { useTranslation } from 'react-i18next';
import {
  nodeDOMAtCoords,
  nodePosAtDOM,
} from '../Extensions/BlockAndDragDrop/helpers';
import './block-menu.less';

const ACTION_CLASS = classNames(
  'action tw:flex tw:cursor-pointer tw:text-primary tw:items-center tw:gap-2 tw:border-none tw:bg-transparent tw:px-3 tw:py-1',
  'tw:transition-all tw:duration-200 tw:ease-[ease] tw:hover:bg-tertiary tw:disabled:cursor-not-allowed'
);

interface BlockMenuProps {
  editor: Editor;
}

export const BlockMenu = (props: BlockMenuProps) => {
  const { t } = useTranslation();
  const { editor } = props;
  const { view, isEditable } = editor;
  const menuRef = useRef<HTMLDivElement>(null);
  const popup = useRef<Instance | null>(null);

  const handleClickBlockHandle = useCallback(
    (event: MouseEvent) => {
      const { view: editorView } = editor;

      const node = nodeDOMAtCoords({
        x: event.clientX + 24 * 4 + 24,
        y: event.clientY,
      });

      if (!(node instanceof Element)) {
        return;
      }

      const nodePos = nodePosAtDOM(node, editorView);
      if (isUndefined(nodePos)) {
        return;
      }
      const nodeSelection = NodeSelection.create(editorView.state.doc, nodePos);

      editor
        .chain()
        .insertContentAt(
          nodeSelection.to,
          { type: 'paragraph' },
          {
            updateSelection: true,
          }
        )
        .focus(nodeSelection.to)
        .run();
    },
    [editor]
  );

  const handleClickDragHandle = useCallback(
    (event: MouseEvent) => {
      const target = event.target as HTMLElement;

      if (target.matches('[data-block-handle]')) {
        handleClickBlockHandle(event);
      }

      if (!target.matches('[data-drag-handle]')) {
        popup.current?.hide();

        return;
      }

      event.preventDefault();
      event.stopPropagation();

      popup.current?.setProps({
        getReferenceClientRect: () => target.getBoundingClientRect(),
      });

      popup.current?.show();
    },
    [view]
  );

  const handleKeyDown = () => {
    popup.current?.hide();
  };

  const handleDuplicate = useCallback(() => {
    const { view } = editor;
    const { state } = view;
    const { selection } = state;

    editor
      .chain()
      .insertContentAt(
        selection.to,
        selection.content().content.firstChild?.toJSON(),
        {
          updateSelection: true,
        }
      )
      .focus(selection.to)
      .run();

    popup.current?.hide();
  }, [editor]);

  const handleDelete = useCallback(() => {
    editor.commands.deleteSelection();
    popup.current?.hide();
  }, [editor]);

  useEffect(() => {
    /**
     * Create a new tippy instance for the block menu if the editor is editable
     */
    if (menuRef.current && isEditable) {
      menuRef.current.remove();
      menuRef.current.style.visibility = 'visible';

      popup.current = tippy(view.dom, {
        getReferenceClientRect: null,
        content: menuRef.current,
        appendTo: 'parent',
        trigger: 'manual',
        interactive: true,
        arrow: false,
        placement: 'top',
        hideOnClick: true,
        onShown: () => {
          menuRef.current?.focus();
        },
      });
    }

    return () => {
      popup.current?.destroy();
      popup.current = null;
    };
  }, [isEditable]);

  useEffect(() => {
    document.addEventListener('click', handleClickDragHandle);
    document.addEventListener('keydown', handleKeyDown);

    return () => {
      document.removeEventListener('click', handleClickDragHandle);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [handleClickDragHandle, handleKeyDown]);

  // tippy moves menuRef's node into its popper. React must only ever remove the
  // wrapper, which stays put; removing the moved node throws NotFoundError when
  // the menu unmounts while the editor stays mounted (editable flips to false).
  return (
    <div>
      <div
        className="block-menu tw:flex tw:max-h-75 tw:flex-col tw:gap-1 tw:overflow-y-auto tw:rounded-sm tw:border tw:border-utility-gray-blue-100 tw:bg-floating tw:py-3"
        data-testid="menu-container"
        ref={menuRef}>
        <button
          className={ACTION_CLASS}
          data-testid="delete-btn"
          onClick={handleDelete}>
          <div className="action-icon-container tw:flex tw:items-center tw:justify-center">
            <Trash01 size={16} />
          </div>
          <div className="action-name tw:font-[inherit] tw:text-(length:--tw-text-md)">
            {t('label.delete')}
          </div>
        </button>

        <button
          className={ACTION_CLASS}
          data-testid="duplicate-btn"
          onClick={handleDuplicate}>
          <div className="action-icon-container tw:flex tw:items-center tw:justify-center">
            <Copy01 size={16} />
          </div>
          <div className="action-name tw:font-[inherit] tw:text-(length:--tw-text-md)">
            {t('label.duplicate')}
          </div>
        </button>
      </div>
    </div>
  );
};

export default BlockMenu;
