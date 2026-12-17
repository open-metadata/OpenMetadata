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
import { FC, lazy } from 'react';
import { useTranslation } from 'react-i18next';
import { FEED_DRAWER_WIDTH } from '../../../constants/Feeds.constants';
import { EntityType } from '../../../enums/entity.enum';
import { useCloseOnNavigation } from '../../../hooks/useCloseOnNavigation';
import { getTaskEntityType } from '../../../utils/TaskUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import TaskPanelHeader from '../ActivityFeedPanel/TaskPanelHeader';
import { useActivityFeedProvider } from '../ActivityFeedProvider/ActivityFeedProvider';

const PANEL_HEADER_CLASS_NAME =
  'tw:px-4 tw:shrink-0 tw:text-lg tw:font-medium tw:leading-snug tw:text-primary';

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

/**
 * The task drawer a task feed card opens. Conversations and activities open
 * in `ConversationDrawer`; this goes once tasks move to `TaskDetailPanel`.
 */
const ActivityFeedDrawer: FC<ActivityFeedDrawerProps> = ({
  open,
  className,
}) => {
  const { t } = useTranslation();
  const { hideDrawer, selectedTask } = useActivityFeedProvider();
  useCloseOnNavigation(hideDrawer);

  if (!selectedTask) {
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
      <TaskPanelHeader
        className={PANEL_HEADER_CLASS_NAME}
        task={selectedTask}
        onCancel={hideDrawer}
      />
      <SlideoutMenu.Content className="tw:min-h-0 tw:flex-1 tw:h-auto tw:gap-0 tw:px-0 tw:md:px-0">
        <div id="feed-panel">
          <TaskTabNew
            isForFeedTab
            isOpenInDrawer
            entityType={getTaskEntityType(selectedTask) ?? EntityType.TABLE}
            task={selectedTask}
          />
        </div>
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default ActivityFeedDrawer;
