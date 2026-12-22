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

import { SlideoutMenu } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { FC, lazy, ReactNode, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { FEED_DRAWER_WIDTH } from '../../../constants/Feeds.constants';
import { EntityType } from '../../../enums/entity.enum';
import { useCloseOnNavigation } from '../../../hooks/useCloseOnNavigation';
import { getTaskEntityType } from '../../../utils/TaskUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import FeedItemDetail from '../ActivityFeedPanel/FeedItemDetail';
import FeedPanelHeader from '../ActivityFeedPanel/FeedPanelHeader';
import TaskPanelHeader from '../ActivityFeedPanel/TaskPanelHeader';
import { useActivityFeedProvider } from '../ActivityFeedProvider/ActivityFeedProvider';
import './activity-feed-drawer.less';

const PANEL_HEADER_CLASS_NAME =
  'tw:px-4 tw:shrink-0 tw:text-lg tw:font-medium tw:leading-snug tw:text-(color:--om-heading-color)';

const TaskTabNew = withSuspenseFallback(
  lazy(() =>
    import('../../Entity/Task/TaskTab/TaskTabNew.component').then((m) => ({
      default: m.TaskTabNew,
    }))
  )
);

interface ActivityFeedDrawerProps {
  open?: boolean;
  className?: string;
}

const ActivityFeedDrawer: FC<ActivityFeedDrawerProps> = ({
  open,
  className,
}) => {
  const { t } = useTranslation();
  const { hideDrawer, selectedThread, selectedTask, selectedActivity } =
    useActivityFeedProvider();
  useCloseOnNavigation(hideDrawer);

  const panel = useMemo((): { header: ReactNode; body: ReactNode } | null => {
    if (selectedTask) {
      return {
        header: (
          <TaskPanelHeader
            className={PANEL_HEADER_CLASS_NAME}
            task={selectedTask}
            onCancel={hideDrawer}
          />
        ),
        body: (
          <TaskTabNew
            isForFeedTab
            isOpenInDrawer
            entityType={getTaskEntityType(selectedTask) ?? EntityType.TABLE}
            task={selectedTask}
          />
        ),
      };
    }

    const header = (
      <FeedPanelHeader
        className={PANEL_HEADER_CLASS_NAME}
        onCancel={hideDrawer}
      />
    );

    if (selectedActivity) {
      return {
        header,
        body: <FeedItemDetail activity={selectedActivity} />,
      };
    }

    if (selectedThread) {
      return {
        header,
        body: (
          <FeedItemDetail className="tw:mx-4 tw:mb-4" feed={selectedThread} />
        ),
      };
    }

    return null;
  }, [selectedTask, selectedActivity, selectedThread, hideDrawer]);

  if (!panel) {
    return null;
  }

  return (
    <SlideoutMenu
      isDismissable
      aria-label={t('label.activity-feed')}
      data-testid="activity-feed-drawer"
      dialogClassName={classNames('tw:items-stretch tw:gap-0', className)}
      isOpen={open}
      width={FEED_DRAWER_WIDTH}
      onOpenChange={(isOpen) => !isOpen && hideDrawer()}>
      {panel.header}
      <SlideoutMenu.Content className="tw:min-h-0 tw:flex-1 tw:h-auto tw:gap-0 tw:px-0 tw:md:px-0">
        <div id="feed-panel">{panel.body}</div>
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default ActivityFeedDrawer;
