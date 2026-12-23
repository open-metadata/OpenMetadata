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

import { lazy, ReactNode, useMemo } from 'react';
import type { ReactGridLayoutProps } from 'react-grid-layout';
import RGL, { WidthProvider } from 'react-grid-layout';
import { useGridLayoutDirection } from '../../../hooks/useGridLayoutDirection';
import type { WidgetConfig } from '../../../interface/customization.interface';
import customizeMyDataPageClassBase from '../../../utils/CustomizeMyDataPageClassBase';
import { getMyDataWidgetBaseKey } from '../../../utils/CustomizeMyDataPageWidgetUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import DeferredWidget from '../../common/DeferredWidget/DeferredWidget.component';
import { TopicCollapseContext } from '../Widgets/Common/TopicWidget/TopicCollapseContext';
import HomeLandingPageSkeleton from './HomeLandingPageSkeleton';
import TopicsSectionHeader from './TopicsSectionHeader';
import { useTopicsView } from './useTopicsView';

const LandingPageWidgetRenderer = withSuspenseFallback(
  lazy(() => import('../LandingPageWidgetRenderer/LandingPageWidgetRenderer'))
);

const ReactGridLayout = WidthProvider(RGL) as React.ComponentType<
  ReactGridLayoutProps & { children?: ReactNode }
>;

interface TopicsSectionProps {
  layout: WidgetConfig[];
  isLoading?: boolean;
  /** Opens the Home editor; without it the button is not shown. */
  onCustomize?: () => void;
}

/** Home's widget grid with its heading, collapse and view controls. */
const TopicsSection = ({
  layout,
  isLoading = false,
  onCustomize,
}: TopicsSectionProps) => {
  const {
    collapseValue,
    columns,
    displayLayout,
    isEveryWidgetCollapsed,
    rowHeight,
    setViewMode,
    toggleAll,
    viewMode,
    widgetHeight,
  } = useTopicsView(layout);

  const widgets = useMemo(
    () =>
      displayLayout.map((widget) => (
        // The widget key is the handle every landing-page test reaches for.
        // The widgets used to carry it individually; now that they share one
        // shell it belongs on the cell that holds them. It is deliberately the
        // *base* key, not `widget.i`: a widget added through the picker carries
        // a `uniqueId` suffix that nothing outside the layout knows about.
        <div
          data-grid={widget}
          data-testid={getMyDataWidgetBaseKey(widget.i)}
          key={widget.i}>
          <DeferredWidget
            data-testid={`deferred-widget-${widget.i}`}
            minHeight={widgetHeight(widget.h)}>
            <LandingPageWidgetRenderer
              currentLayout={displayLayout}
              widgetConfig={widget}
            />
          </DeferredWidget>
        </div>
      )),
    [displayLayout, widgetHeight]
  );

  // react-grid-layout has known RTL issues; the grid wrapper is pinned to ltr.
  useGridLayoutDirection(isLoading);

  return (
    <section data-testid="topics-to-catch-up-on">
      <TopicsSectionHeader
        isEveryWidgetCollapsed={isEveryWidgetCollapsed}
        isToggleAllDisabled={layout.length === 0}
        viewMode={viewMode}
        onCustomize={onCustomize}
        onToggleAll={toggleAll}
        onViewModeChange={setViewMode}
      />

      {isLoading ? (
        <HomeLandingPageSkeleton />
      ) : (
        <TopicCollapseContext.Provider value={collapseValue}>
          <div dir="ltr">
            <ReactGridLayout
              cols={columns}
              containerPadding={[0, 0]}
              isDraggable={false}
              isResizable={false}
              key={viewMode}
              margin={[
                customizeMyDataPageClassBase.landingPageWidgetMargin,
                customizeMyDataPageClassBase.landingPageWidgetMargin,
              ]}
              rowHeight={rowHeight}>
              {widgets}
            </ReactGridLayout>
          </div>
        </TopicCollapseContext.Provider>
      )}
    </section>
  );
};

export default TopicsSection;
