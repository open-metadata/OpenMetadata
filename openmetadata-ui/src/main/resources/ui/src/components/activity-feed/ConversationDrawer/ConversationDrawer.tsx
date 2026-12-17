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
  Box,
  Button,
  FeaturedIcon,
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ArrowLeft,
  MessageChatSquare,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { lazy, RefObject, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { FEED_DRAWER_WIDTH } from '../../../constants/Feeds.constants';
import { observerOptions } from '../../../constants/Mydata.constants';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Conversation } from '../../../generated/entity/feed/conversation';
import { useCloseOnNavigation } from '../../../hooks/useCloseOnNavigation';
import { useElementInView } from '../../../hooks/useElementInView';
import { createConversation } from '../../../rest/conversationsAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import FeedItemDetail from '../../ActivityFeed/ActivityFeedPanel/FeedItemDetail';
import FeedPanelBodyV1New from '../../ActivityFeed/ActivityFeedPanel/FeedPanelBodyV1New';
import ActivityFeedProvider, {
  useActivityFeedProvider,
} from '../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import {
  useFeedConversations,
  useLoadMoreWhenInView,
} from '../../ActivityFeed/ActivityFeedProvider/useFeedLists';
import FeedFieldPath from '../../ActivityFeed/Shared/FeedFieldPath/FeedFieldPath';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import Loader from '../../common/Loader/Loader';
import { getConversationSubject } from './ConversationDrawer.utils';

const CommentComposer = withSuspenseFallback(
  lazy(() => import('../../common/CommentComposer/CommentComposer'))
);

const TITLE_ID = 'conversation-drawer-title';

export type ConversationDrawerProps = {
  open: boolean;
  onClose: () => void;
} & (
  | { threadLink: string; conversation?: never; activity?: never }
  | { conversation: Conversation; threadLink?: never; activity?: never }
  | { activity: ActivityEvent; threadLink?: never; conversation?: never }
);

const ConversationDrawerView = ({
  open,
  onClose,
  threadLink,
  conversation,
  activity,
}: ConversationDrawerProps) => {
  const { t } = useTranslation();
  const { selectedThread, setActiveThread } = useActivityFeedProvider();
  const [showNewConversation, setShowNewConversation] = useState(false);
  const [elementRef, isInView] = useElementInView(observerOptions);
  useCloseOnNavigation(onClose);

  const isListMode = Boolean(threadLink);
  const about = threadLink ?? conversation?.about ?? activity?.about;
  const subject = getConversationSubject(about);
  const conversationParams = useMemo(
    () => ({ entityLink: threadLink }),
    [threadLink]
  );
  const conversationList = useFeedConversations(conversationParams, {
    enabled: isListMode,
    entityLabel: t('label.conversation-plural-lowercase'),
  });
  const conversations = conversationList.items;
  const isListLoading = conversationList.isBusy;
  const hasNoConversations = conversations.length === 0 && !isListLoading;
  const openConversation = isListMode ? selectedThread : undefined;
  const canStartConversation =
    isListMode && conversations.length > 0 && !openConversation;

  useLoadMoreWhenInView(conversationList, isInView && isListMode);

  // A thread picked for another link must not open on this one.
  useEffect(() => {
    if (isListMode) {
      setActiveThread(undefined);
    }
  }, [isListMode, threadLink, setActiveThread]);

  const onPostConversation = async (message: string) => {
    if (!threadLink) {
      return;
    }
    try {
      const created = await createConversation({ about: threadLink, message });
      conversationList.prepend(created);
      setShowNewConversation(false);
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.create-entity-error', { entity: t('label.conversation') })
      );
    }
  };

  const renderList = () => (
    <>
      {(showNewConversation || hasNoConversations) && (
        <Box align="stretch" direction="col" gap={2}>
          <Typography as="p">{t('message.new-conversation')}</Typography>
          <CommentComposer
            // Shown on demand, or on an empty list just opened, so it takes focus.
            focused
            placeHolder={t('message.enter-a-field', {
              field: t('label.message-lowercase'),
            })}
            onSave={onPostConversation}
          />
        </Box>
      )}
      <Box direction="col" gap={3}>
        {conversations.map((item) => (
          <FeedPanelBodyV1New
            isThreadPanel
            feed={item}
            isActive={false}
            key={item.id}
            onFeedClick={setActiveThread}
          />
        ))}
      </Box>
      <div
        data-testid="observer-element"
        id="observer-element"
        ref={elementRef as RefObject<HTMLDivElement>}>
        {isListLoading ? <Loader /> : null}
      </div>
    </>
  );

  const renderBody = () => {
    if (conversation) {
      return <FeedItemDetail feed={conversation} />;
    }
    if (activity) {
      return <FeedItemDetail activity={activity} />;
    }
    if (openConversation) {
      return (
        <>
          <Button
            className="tw:self-start"
            color="link-gray"
            data-testid="thread-back"
            iconLeading={ArrowLeft}
            size="sm"
            onClick={() => setActiveThread(undefined)}>
            {t('label.back')}
          </Button>
          <FeedItemDetail feed={openConversation} />
        </>
      );
    }

    return renderList();
  };

  return (
    <SlideoutMenu
      aria-labelledby={TITLE_ID}
      data-testid="activity-feed-drawer"
      isOpen={open}
      variant="floating"
      width={FEED_DRAWER_WIDTH}
      onOpenChange={(isOpen) => !isOpen && onClose()}>
      <SlideoutMenu.Header closeButtonTestId="closeDrawer" onClose={onClose}>
        <FeaturedIcon
          color="gray"
          icon={MessageChatSquare}
          size="sm"
          theme="modern"
        />
        <Box className="tw:min-w-0 tw:flex-1" direction="col">
          <Typography
            data-testid="header-title"
            id={TITLE_ID}
            size="text-md"
            weight="medium">
            {t('label.conversation')}
          </Typography>
          <Box
            inline
            align="center"
            className="tw:min-w-0 tw:gap-1.5"
            data-testid="conversation-drawer-subtitle">
            <Typography
              as="span"
              className="tw:min-w-0 tw:truncate"
              color="secondary"
              size="text-sm">
              {subject.entityName}
            </Typography>
            <FeedFieldPath
              truncateColumn
              about={about}
              entityType={subject.entityType}
            />
          </Box>
        </Box>
        {canStartConversation && (
          <Button
            color="secondary"
            data-testid="add-new-conversation"
            iconLeading={Plus}
            size="sm"
            onPress={() => setShowNewConversation(true)}>
            {t('label.create')}
          </Button>
        )}
      </SlideoutMenu.Header>
      <SlideoutMenu.Content id="thread-panel">
        {renderBody()}
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

/**
 * The one conversation drawer (ADR:2026-12-16-the-conversation-drawer-is-the-floating-slideout).
 * Opened on a field or entity link it lists that link's conversations and
 * opens one in place; opened on a conversation or activity it shows just that.
 * List mode carries its own feed provider: its hosts (GenericProvider, the
 * article page) are not always inside one, and the conversation it opens must
 * not replace the page's selection.
 */
const ConversationDrawer = (props: ConversationDrawerProps) =>
  props.threadLink ? (
    <ActivityFeedProvider>
      <ConversationDrawerView {...props} />
    </ActivityFeedProvider>
  ) : (
    <ConversationDrawerView {...props} />
  );

export default ConversationDrawer;
