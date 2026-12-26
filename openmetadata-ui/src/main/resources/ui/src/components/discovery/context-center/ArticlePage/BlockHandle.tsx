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
  ArticleAdd,
  ArticleAgent,
  ArticleComment,
  ArticleDelete,
  ArticleDuplicate,
  ArticleGrip,
  ArticleMoveDown,
  ArticleMoveUp,
} from '@openmetadata/ui-core-components/icons';
import type { Editor } from '@tiptap/core';
import classNames from 'classnames';
import { FC, RefObject } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_STYLES, BLOCK_MENU_STYLES } from './ArticlePage.styles';
import { ComposeKind } from './ArticlePage.types';
import { TURN_INTO } from './blocks.constants';
import {
  addBlockBelow,
  Block,
  BlockType,
  deleteBlock,
  duplicateBlock,
  getBlockFrom,
  getBlockType,
  getBlockWords,
  isTextBlock,
  moveBlock,
  turnInto,
} from './blocks.utils';
import { TextRange } from './reviewAnchor.utils';
import { useActionsMenu } from './useActionsMenu';
import { useBlockHandle } from './useBlockHandle';
import { useReviewAgent } from './useReviewAgent';

interface BlockHandleProps {
  editor: Editor;
  /** The element the handle is positioned in. */
  documentRef: RefObject<HTMLElement>;
  /** The agent answers with suggestions, so only for someone who may suggest too. */
  canAskAgent: boolean;
  /** Unset for someone who may not comment. */
  onCompose?: (kind: ComposeKind, range: TextRange) => void;
}

interface BlockTalkProps extends Pick<BlockHandleProps, 'canAskAgent'> {
  block: Block;
  onCompose: NonNullable<BlockHandleProps['onCompose']>;
  onDone: () => void;
}

/** Comments on the block's words, or asks the agent about them. */
const BlockTalk: FC<BlockTalkProps> = ({
  block,
  canAskAgent,
  onCompose,
  onDone,
}) => {
  const { t } = useTranslation();
  const agent = useReviewAgent();
  const compose = (kind: ComposeKind) => () => {
    const words = getBlockWords(block);
    if (words) {
      onCompose(kind, words);
    }
    onDone();
  };

  return (
    <>
      <button
        className={BLOCK_MENU_STYLES.item}
        role="menuitem"
        type="button"
        onClick={compose('comment')}>
        <ArticleComment size={17} />
        {t('label.comment')}
      </button>
      {canAskAgent && agent && (
        <button
          className={BLOCK_MENU_STYLES.item}
          role="menuitem"
          type="button"
          onClick={compose('ask')}>
          <ArticleAgent size={17} />
          {t('label.ask-an-agent-to-edit')}
        </button>
      )}
    </>
  );
};

/** The controls beside a block: one adds a block below it, the other opens its actions. */
const BlockHandle: FC<BlockHandleProps> = ({
  editor,
  documentRef,
  canAskAgent,
  onCompose,
}) => {
  const { t } = useTranslation();
  const { place, isPointed, moveTo } = useBlockHandle(editor, documentRef);
  const { isOpen, close, containerRef, buttonProps, menuProps } =
    useActionsMenu();

  const block = place && getBlockFrom(editor.state.doc, place.from);
  if (!place || !block) {
    return null;
  }

  const run = (action: (target: Block) => void) => () => {
    action(block);
    close();
  };
  /** The menu held the focus, which goes on in the text. */
  const change = (action: (target: Block) => void) =>
    run((target) => {
      action(target);
      editor.view.focus();
    });
  const move = (by: -1 | 1) => () => moveTo(moveBlock(editor, block, by));
  const currentType = getBlockType(editor.state.doc, block);
  const turn = (type: BlockType) =>
    run(() => turnInto(editor, block.from + 1, type));

  return (
    <div
      className={classNames(
        BLOCK_MENU_STYLES.handle,
        'tw:transition-opacity tw:duration-[120ms] tw:focus-within:opacity-100 tw:hover:opacity-100',
        isOpen || isPointed ? 'tw:z-20 tw:opacity-100' : 'tw:opacity-0'
      )}
      ref={containerRef}
      style={{ top: place.top }} // style-guard-allow: beside the block under the pointer
    >
      <button
        aria-label={t('label.add-a-block-below')}
        className={BLOCK_MENU_STYLES.handleButton}
        type="button"
        onClick={run((target) => addBlockBelow(editor, target))}>
        <ArticleAdd size={18} />
      </button>
      <button
        {...buttonProps}
        aria-label={t('label.block-action-plural')}
        className={
          isOpen
            ? BLOCK_MENU_STYLES.handleButtonOn
            : BLOCK_MENU_STYLES.handleButton
        }
        type="button">
        <ArticleGrip size={18} />
      </button>
      {isOpen && (
        <div
          {...menuProps}
          aria-label={t('label.block-action-plural')}
          className={`${ARTICLE_STYLES.menu} ${BLOCK_MENU_STYLES.actions}`}>
          {isTextBlock(block) && (
            <>
              <div className={BLOCK_MENU_STYLES.turnInto}>
                {t('label.turn-into')}
              </div>
              <div className={BLOCK_MENU_STYLES.turnIntoRow}>
                {TURN_INTO.map(({ type, labelKey }) => (
                  <button
                    aria-checked={type === currentType}
                    className={
                      type === currentType
                        ? BLOCK_MENU_STYLES.turnIntoButtonOn
                        : BLOCK_MENU_STYLES.turnIntoButton
                    }
                    key={type}
                    role="menuitemradio"
                    type="button"
                    onClick={turn(type)}>
                    {t(labelKey)}
                  </button>
                ))}
              </div>
              {onCompose && (
                <BlockTalk
                  block={block}
                  canAskAgent={canAskAgent}
                  onCompose={onCompose}
                  onDone={close}
                />
              )}
            </>
          )}
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={change((target) => duplicateBlock(editor, target))}>
            <ArticleDuplicate size={17} />
            {t('label.duplicate')}
          </button>
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={move(-1)}>
            <ArticleMoveUp size={17} />
            {t('label.move-up')}
          </button>
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={move(1)}>
            <ArticleMoveDown size={17} />
            {t('label.move-down')}
          </button>
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={change((target) => deleteBlock(editor, target))}>
            <ArticleDelete size={17} />
            {t('label.delete')}
          </button>
        </div>
      )}
    </div>
  );
};

export default BlockHandle;
