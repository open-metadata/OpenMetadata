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

import { Box, ButtonUtility, Tabs } from '@openmetadata/ui-core-components';
import { Collapse, Expand } from '@openmetadata/ui-core-components/icons';

import classNames from 'classnames';
import { isEmpty, noop } from 'lodash';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { PageType } from '../../../generated/system/ui/page';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useCustomPages } from '../../../hooks/useCustomPages';
import type { FeedCounts } from '../../../interface/feed.interface';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import { getReviewTab } from '../../../utils/GlossaryUtils';
import { getGlossaryTermDetailsPath } from '../../../utils/RouterUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { ActivityFeedLayoutType } from '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import Loader from '../../common/Loader/Loader';
import { useGlossaryStore } from '../useGlossary.store';
import './glossary-details.less';
import type { GlossaryDetailsProps } from './GlossaryDetails.interface';

const GlossaryHeader = withSuspenseFallback(
  lazy(() => import('../GlossaryHeader/GlossaryHeader.component'))
);

const ActivityFeedTabLabel = withSuspenseFallback(
  lazy(() => import('../../activity-feed/ActivityFeed/ActivityFeedTabLabel'))
);
const ActivityFeedTab = withSuspenseFallback(
  lazy(() =>
    import('../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.component').then(
      (module) => ({ default: module.ActivityFeedTab })
    )
  )
);

const TabsLabel = withSuspenseFallback(
  lazy(() => import('../../common/TabsLabel/TabsLabel.component'))
);

const GenericTab = withSuspenseFallback(
  lazy(() =>
    import('../../Customization/GenericTab/GenericTab').then((module) => ({
      default: module.GenericTab,
    }))
  )
);

const OntologyExplorer = withSuspenseFallback(
  lazy(() => import('../../OntologyExplorer/OntologyExplorer'))
);

const GlossaryDetails = ({
  updateVote,
  handleGlossaryDelete,
  isVersionView,
  toggleTabExpanded,
  isTabExpanded,
}: GlossaryDetailsProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const isAiMode = useIsAiMode();
  const { activeGlossary: glossary } = useGlossaryStore();
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const { onAddGlossaryTerm } = useGlossaryStore();

  // Since we are rendering this component for all customized tabs we need tab ID to get layout form store
  const { tab: activeTab } = useRequiredParams<{ tab: EntityTabs }>();
  const { customizedPage, isLoading } = useCustomPages(PageType.Glossary);

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    getFeedCounts(
      EntityType.GLOSSARY,
      glossary.fullyQualifiedName ?? '',
      handleFeedCount
    );
  };

  const fetchTaskCounts = useCallback(() => {
    const fqn = glossary.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityTaskCountsInto(fqn, setFeedCount);
    }
  }, [glossary.fullyQualifiedName]);

  const fetchActivityCount = useCallback(() => {
    const fqn = glossary.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityActivityCountInto(EntityType.GLOSSARY, fqn, setFeedCount);
    }
  }, [glossary.fullyQualifiedName]);

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      navigate(
        getGlossaryTermDetailsPath(glossary.fullyQualifiedName ?? '', activeKey)
      );
    }
  };

  const tabs = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const items = [
      {
        label: (
          <TabsLabel
            count={glossary.termCount ?? glossary.childrenCount ?? 0}
            id={EntityTabs.TERMS}
            isActive={activeTab === EntityTabs.TERMS}
            name={tabLabelMap[EntityTabs.TERMS] ?? t('label.term-plural')}
          />
        ),
        key: EntityTabs.TERMS,
        children: <GenericTab type={PageType.Glossary} />,
      },
      ...(!isVersionView
        ? [
            getReviewTab({
              activeTab,
              entityFqn: glossary.fullyQualifiedName ?? '',
              name: tabLabelMap[EntityTabs.REVIEW],
              openTaskCount: feedCount.openTaskCount,
              onTasksChange: fetchTaskCounts,
            }),
            {
              label: (
                <TabsLabel
                  id={EntityTabs.RELATIONS_GRAPH}
                  isActive={activeTab === EntityTabs.RELATIONS_GRAPH}
                  name={
                    tabLabelMap[EntityTabs.RELATIONS_GRAPH] ??
                    t('label.relations-graph')
                  }
                />
              ),
              key: EntityTabs.RELATIONS_GRAPH,
              children: (
                <OntologyExplorer
                  glossaryId={glossary.id}
                  height="100%"
                  scope="glossary"
                />
              ),
            },
            {
              label: (
                <ActivityFeedTabLabel
                  count={feedCount.totalCount}
                  entityType={EntityType.GLOSSARY}
                  id={EntityTabs.ACTIVITY_FEED}
                  isActive={activeTab === EntityTabs.ACTIVITY_FEED}
                  name={
                    tabLabelMap[EntityTabs.ACTIVITY_FEED] ??
                    t('label.activity-feed-and-task-plural')
                  }
                />
              ),
              key: EntityTabs.ACTIVITY_FEED,
              children: (
                <ActivityFeedTab
                  refetchFeed
                  entityFeedTotalCount={feedCount.totalCount}
                  entityType={EntityType.GLOSSARY}
                  feedCount={feedCount}
                  hasGlossaryReviewer={!isEmpty(glossary.reviewers)}
                  layoutType={ActivityFeedLayoutType.THREE_PANEL}
                  owners={glossary.owners}
                  onFeedUpdate={getEntityFeedCount}
                  onUpdateEntityDetails={noop}
                  onUpdateFeedCount={handleFeedCount}
                />
              ),
            },
          ]
        : []),
    ];

    return getDetailsTabWithNewLabel(
      items,
      customizedPage?.tabs,
      EntityTabs.TERMS
    );
  }, [
    customizedPage?.tabs,
    glossary.fullyQualifiedName,
    // Activity and task reads resolve separately, and the tab body consumes
    // the complete count object as well as the total shown in its label.
    feedCount,
    fetchTaskCounts,
    handleFeedCount,
    activeTab,
    isVersionView,
  ]);

  useEffect(() => {
    Promise.all([fetchTaskCounts(), fetchActivityCount()]);
  }, [glossary.fullyQualifiedName]);

  const fillsSpaceUnderHeader = (key: string) =>
    key === EntityTabs.RELATIONS_GRAPH ||
    (isAiMode && key === EntityTabs.ACTIVITY_FEED);

  const isExpandViewSupported = useMemo(
    () => checkIfExpandViewSupported(tabs[0], activeTab, PageType.Glossary),
    [tabs[0], activeTab]
  );

  if (isLoading) {
    return <Loader />;
  }

  return (
    <Box
      className="glossary-details tw:h-full"
      data-testid="glossary-details"
      direction="col"
      gap={3}>
      <div className="tw:flex-none">
        <GlossaryHeader
          openTaskCount={feedCount.openTaskCount}
          updateVote={updateVote}
          onAddGlossaryTerm={onAddGlossaryTerm}
          onDelete={handleGlossaryDelete}
        />
      </div>
      <div className="glossary-page-tabs tw:min-h-0 tw:flex-auto">
        <Tabs
          className="tw:min-h-0 tw:flex-1 tw:gap-3"
          data-testid="tabs"
          selectedKey={getRenderedActiveTab(tabs, activeTab, EntityTabs.TERMS)}
          onSelectionChange={(key) => handleTabChange(String(key))}>
          <Tabs.List
            actions={
              isExpandViewSupported && (
                <ButtonUtility
                  data-testid="tab-expand-button"
                  icon={isTabExpanded ? Collapse : Expand}
                  size="lg"
                  tooltip={
                    isTabExpanded ? t('label.collapse') : t('label.expand')
                  }
                  onClick={toggleTabExpanded}
                />
              )
            }
            size="sm"
            type="underline"
            variant="card">
            {tabs.map(({ key, label }) => (
              <Tabs.Item id={key} key={key}>
                {label}
              </Tabs.Item>
            ))}
          </Tabs.List>
          {tabs.map(({ key, children }) => (
            <Tabs.Panel
              className={classNames('tw:flex tw:flex-col', {
                // The graph pins its toolbar to its own bottom edge, and the AI
                // mode feed fits itself to its panel, so both fill the space
                // left under the header rather than a fixed viewport calc that
                // ignores the header's actual height.
                'tw:min-h-0 tw:flex-1': fillsSpaceUnderHeader(key),
                'tw:overflow-hidden': key === EntityTabs.RELATIONS_GRAPH,
                // The widget grid sizes itself to its content, so the panel
                // scrolls to keep the last terms and pagination reachable.
                'tw:overflow-y-auto': key !== EntityTabs.RELATIONS_GRAPH,
                'tw:h-[calc(100vh-176px-var(--navbar-height))]':
                  !fillsSpaceUnderHeader(key),
              })}
              id={key}
              key={key}>
              {children}
            </Tabs.Panel>
          ))}
        </Tabs>
      </div>
    </Box>
  );
};

export default GlossaryDetails;
