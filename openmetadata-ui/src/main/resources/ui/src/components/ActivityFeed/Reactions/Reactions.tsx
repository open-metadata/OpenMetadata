/*
 *  Copyright 2022 Collate.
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

import '@github/g-emoji-element';
import {
  ButtonUtility,
  Popover,
  PopoverTrigger,
} from '@openmetadata/ui-core-components';
import { FaceSmile } from '@openmetadata/ui-core-components/icons';
import { groupBy } from 'lodash';
import { FC, MouseEvent, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  REACTION_LIST,
  REACTION_TYPE_LIST,
} from '../../../constants/reactions.constant';
import { ReactionOperation } from '../../../enums/reactions.enum';
import {
  Reaction as ReactionProp,
  ReactionType,
} from '../../../generated/type/reaction';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import Emoji from './Emoji';
import Reaction from './Reaction';

interface ReactionsProps {
  reactions: ReactionProp[];
  /**
   * What the tray marks as already picked; defaults to `reactions`. Lets a
   * reaction shown outside the pills (the Inbox's Like is the thumbs up) still
   * read as picked, and be taken back, in the tray.
   */
  pickedReactions?: ReactionProp[];
  onReactionSelect: (
    reaction: ReactionType,
    operation: ReactionOperation
  ) => void | Promise<void>;
}

const Reactions: FC<ReactionsProps> = ({
  reactions,
  pickedReactions = reactions,
  onReactionSelect,
}) => {
  const { t } = useTranslation();
  const [visible, setVisible] = useState(false);
  const { currentUser } = useApplicationStore();

  const hide = () => {
    setVisible(false);
  };

  /**
   *
   * @param reactionType
   * @returns true if current user has reacted with {reactionType}
   */
  const isReacted = (reactionType: ReactionType) => {
    return pickedReactions.some(
      (reactionItem) =>
        reactionItem.user.id === currentUser?.id &&
        reactionType === reactionItem.reactionType
    );
  };

  // prepare reaction list for reaction popover
  const reactionList = REACTION_LIST.map((reaction) => {
    return (
      <Reaction
        isReacted={isReacted(reaction.reaction)}
        key={reaction.reaction}
        reaction={reaction}
        onHide={hide}
        onReactionSelect={onReactionSelect}
      />
    );
  });

  // The tray goes once every reaction is picked: there is nothing left to add,
  // and each pill takes its own back.
  const canAddReaction = REACTION_LIST.some(
    ({ reaction }) => !isReacted(reaction)
  );

  // prepare dictionary for each emojis and corresponding users list
  const modifiedReactionObject = groupBy(reactions, 'reactionType');

  // prepare reacted emoji list
  const emojis = REACTION_TYPE_LIST.map((reaction) => {
    const reactionListValue = modifiedReactionObject[reaction];

    return (
      reactionListValue && (
        <Emoji
          key={reaction}
          reaction={reaction}
          reactionList={reactionListValue}
          onReactionSelect={onReactionSelect}
        />
      )
    );
  });

  const addReactionLabel = t('label.add-entity', {
    entity: t('label.reaction-lowercase-plural'),
  });

  return (
    <div
      // Many reactions wrap onto a second row rather than past the card.
      className="tw:inline-flex tw:flex-wrap tw:items-center tw:gap-1.5"
      data-testid="feed-reaction-container">
      {emojis}
      {canAddReaction && (
        <PopoverTrigger isOpen={visible} onOpenChange={setVisible}>
          <ButtonUtility
            // The pill matches the reaction chips beside it.
            className="tw:h-6.5 tw:w-7 tw:rounded-full! tw:p-1! tw:*:data-icon:size-4 tw:*:data-icon:text-fg-secondary tw:hover:*:data-icon:text-fg-secondary_hover"
            data-testid="add-reactions"
            icon={FaceSmile}
            size="sm"
            tooltip={addReactionLabel}
            onClick={(e: MouseEvent) => e.stopPropagation()}
          />
          <Popover
            arrow
            containerClassName="tw:flex tw:gap-2 tw:p-1"
            data-testid="feed-reactions-popover"
            placement="top start">
            {reactionList}
          </Popover>
        </PopoverTrigger>
      )}
    </div>
  );
};

export default Reactions;
