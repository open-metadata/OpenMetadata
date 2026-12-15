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

import { Card } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { isUndefined } from 'lodash';
import { FC, memo, useCallback } from 'react';
import ActivityFeedCardNew from '../ActivityFeedCardNew/ActivityFeedcardNew.component';
import {
  CARD_CONTAINER_CLASS_NAME,
  handleCardContainerKeyDown,
} from '../ActivityFeedCardNew/ActivityFeedcardNew.utils';
import './feed-panel-body-v1.less';
import { FeedPanelBodyPropV1 } from './FeedPanelBodyV1.interface';

// The card is a button only when someone handles its press.
const getCardContainerProps = (onActivate?: () => void) => ({
  className: classNames(
    'activity-feed-card-container',
    CARD_CONTAINER_CLASS_NAME,
    { 'tw:cursor-pointer': onActivate }
  ),
  ...(onActivate && {
    role: 'button',
    tabIndex: 0,
    onClick: onActivate,
    onKeyDown: handleCardContainerKeyDown(onActivate),
  }),
});

const FeedPanelBodyV1: FC<FeedPanelBodyPropV1> = ({
  feed,
  activity,
  showThread,
  onFeedClick,
  onActivityClick,
  isActive,
  showActivityFeedEditor = false,
  isForFeedTab = false,
  isOpenInDrawer = false,
  isThreadPanel,
}) => {
  const isActivityEvent = !isUndefined(activity);

  const handleFeedClick = useCallback(() => {
    if (feed && !isActive) {
      onFeedClick?.(feed);
    }
  }, [onFeedClick, feed, isActive]);

  const handleActivityClick = useCallback(() => {
    if (activity && !isActive) {
      onActivityClick?.(activity);
    }
  }, [onActivityClick, activity, isActive]);

  if (isActivityEvent) {
    return (
      <Card
        data-testid="message-container"
        variant="ghost"
        {...getCardContainerProps(
          onActivityClick ? handleActivityClick : undefined
        )}>
        <ActivityFeedCardNew
          activity={activity}
          isActive={isActive}
          isForFeedTab={isForFeedTab}
          isOpenInDrawer={isOpenInDrawer}
          showActivityFeedEditor={showActivityFeedEditor}
          showThread={showThread}
          onActivityClick={onActivityClick}
        />
      </Card>
    );
  }

  if (!feed) {
    return null;
  }

  // In the thread panel only Reply opens the conversation; the card itself is
  // not a button.
  if (isThreadPanel) {
    return (
      <Card
        className={`activity-feed-card-container ${CARD_CONTAINER_CLASS_NAME}`}
        data-testid="message-container"
        variant="ghost">
        <ActivityFeedCardNew
          isThreadPanel
          feed={feed}
          isActive={isActive}
          showThread={showThread}
          onReplyPress={handleFeedClick}
        />
      </Card>
    );
  }

  return (
    <Card
      data-testid="message-container"
      variant="ghost"
      {...getCardContainerProps(onFeedClick ? handleFeedClick : undefined)}>
      <ActivityFeedCardNew
        feed={feed}
        isActive={isActive}
        isForFeedTab={isForFeedTab}
        showActivityFeedEditor={showActivityFeedEditor}
        showThread={showThread}
      />
    </Card>
  );
};

export default memo(FeedPanelBodyV1);
