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
import { Card } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import ActivityFeedCardNew from '../ActivityFeedCardNew/ActivityFeedcardNew.component';
import './feed-panel-body-v1.less';

type FeedItemDetailProps = { className?: string } & (
  | { feed: Conversation; activity?: never }
  | { activity: ActivityEvent; feed?: never }
);

/**
 * An open conversation or activity, with its replies and reply box, as the
 * feed drawer and the activity thread panel show it. A conversation is framed
 * like the list's cards; overflow stays visible so the composer's mention list
 * can open below the frame.
 */
const FeedItemDetail = ({ feed, activity, className }: FeedItemDetailProps) =>
  activity ? (
    <ActivityFeedCardNew
      isForFeedTab
      isOpenInDrawer
      showThread
      activity={activity}
    />
  ) : (
    <Card
      className={classNames('tw:overflow-visible', className)}
      data-testid="message-container">
      <ActivityFeedCardNew
        isForFeedTab
        isOpenInDrawer
        isThreadPanel
        showThread
        feed={feed}
      />
    </Card>
  );

export default FeedItemDetail;
