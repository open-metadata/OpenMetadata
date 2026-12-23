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

import {
  Box,
  Button,
  FeaturedIcon,
  Typography,
} from '@openmetadata/ui-core-components';
import { LayoutGrid01, Plus } from '@openmetadata/ui-core-components/icons';
import { compare } from 'fast-json-patch';
import { isEmpty } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import RGL, {
  Layout,
  ReactGridLayoutProps,
  WidthProvider,
} from 'react-grid-layout';
import { useTranslation } from 'react-i18next';
import {
  CustomiseHomeModalSelectedKey,
  LandingPageWidgetKeys,
} from '../../../../enums/CustomizablePage.enum';
import { Document } from '../../../../generated/entity/docStore/document';
import { Page } from '../../../../generated/system/ui/page';
import { PageType } from '../../../../generated/system/ui/uiCustomization';
import { useGridLayoutDirection } from '../../../../hooks/useGridLayoutDirection';
import { WidgetConfig } from '../../../../pages/CustomizablePage/CustomizablePage.interface';
import { useCustomizeStore } from '../../../../pages/CustomizablePage/CustomizeStore';
import {
  getAddWidgetHandler,
  getLandingPageLayoutWithEmptyWidgetPlaceholder,
  getLayoutUpdateHandler,
  getRemoveWidgetHandler,
  getUniqueFilteredLayout,
} from '../../../../utils/CustomizableLandingPagePureUtils';
import { getWidgetFromKey } from '../../../../utils/CustomizableLandingPageUtils';
import customizeMyDataPageClassBase from '../../../../utils/CustomizeMyDataPageClassBase';
import { resolveLandingPageLayout } from '../../../../utils/CustomizeMyDataPageLayoutUtils';
import { getMyDataWidgetBaseKey } from '../../../../utils/CustomizeMyDataPageWidgetUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { NavigationBlocker } from '../../../common/NavigationBlocker/NavigationBlocker';
import { AdvanceSearchProvider } from '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';
import PageLayoutV1 from '../../../PageLayoutV1/PageLayoutV1';
import CustomiseHomeModal from '../CustomiseHomeModal/CustomiseHomeModal';
import { CustomizablePageHeader } from '../CustomizablePageHeader/CustomizablePageHeader';
import './customize-my-data.less';
import { CustomizeMyDataProps } from './CustomizeMyData.interface';
const ReactGridLayout = WidthProvider(RGL) as React.ComponentType<
  ReactGridLayoutProps & { children?: React.ReactNode }
>;

function CustomizeMyData({
  personaDetails,
  initialPageData,
  backgroundColor,
  onSaveLayout,
  onBackgroundColorUpdate,
  embeddedMode,
  onLayoutChange,
}: Readonly<CustomizeMyDataProps>) {
  const { t } = useTranslation();
  const { currentPageType } = useCustomizeStore();

  // The editor has to read the persona's layout exactly as HomeLandingPage
  // does, or it offers an arrangement the home page will not render: retired
  // and excluded widgets resolve to render-nothing components and leave holes,
  // and an `x` saved against a wider grid strands the column it vacated.
  const normalizedLayout = useMemo(
    () =>
      resolveLandingPageLayout(
        initialPageData?.layout as WidgetConfig[] | undefined
      ),
    [initialPageData?.layout]
  );

  const [layout, setLayout] = useState<Array<WidgetConfig>>(() =>
    getLandingPageLayoutWithEmptyWidgetPlaceholder(normalizedLayout)
  );

  const [placeholderWidgetKey, setPlaceholderWidgetKey] = useState<string>(
    LandingPageWidgetKeys.EMPTY_WIDGET_PLACEHOLDER
  );
  const [isWidgetModalOpen, setIsWidgetModalOpen] = useState<boolean>(false);

  const emptyWidgetPlaceholder = useMemo(
    () => layout.find((widget) => widget.i.endsWith('.EmptyWidgetPlaceholder')),
    [layout]
  );

  const maxRows = useMemo(() => {
    return (
      (emptyWidgetPlaceholder?.y ?? 0) +
      customizeMyDataPageClassBase.defaultWidgetHeight
    );
  }, [emptyWidgetPlaceholder]);

  const handlePlaceholderWidgetKey = useCallback((value: string) => {
    setPlaceholderWidgetKey(value);
  }, []);

  const handleRemoveWidget = useCallback((widgetKey: string) => {
    setLayout(getRemoveWidgetHandler(widgetKey));
  }, []);

  const handleMainPanelAddWidget = useCallback(
    (
      newWidgetData: Document,
      placeholderWidgetKey: string,
      widgetSize: number
    ) => {
      setLayout(
        getAddWidgetHandler(
          newWidgetData,
          placeholderWidgetKey,
          widgetSize,
          customizeMyDataPageClassBase.landingPageMaxGridSize,
          (widgetName) =>
            customizeMyDataPageClassBase.getWidgetHeight(widgetName)
        )
      );
      setIsWidgetModalOpen(false);
    },
    []
  );

  /**
   * Optimized layout update handler that prevents unnecessary re-renders during drag and drop
   * Uses functional state updates to avoid stale closures and improve performance
   */
  const handleLayoutUpdate = useCallback((updatedLayout: Layout[]) => {
    if (!isEmpty(updatedLayout)) {
      setLayout((currentLayout) => {
        if (!isEmpty(currentLayout)) {
          return getLayoutUpdateHandler(updatedLayout)(currentLayout);
        }

        return currentLayout;
      });
    }
  }, []);

  const handleOpenCustomiseHomeModal = useCallback(() => {
    setIsWidgetModalOpen(true);
  }, []);

  const handleCloseCustomiseHomeModal = useCallback(() => {
    setIsWidgetModalOpen(false);
  }, []);

  const addedWidgetsList = useMemo(
    () =>
      layout
        .filter((widget) => widget.i.startsWith('KnowledgePanel'))
        .map((widget) => widget.i),
    [layout]
  );

  const disableSave = useMemo(() => {
    const filteredLayout = layout.filter((widget) =>
      widget.i.startsWith('KnowledgePanel')
    );

    // Compare the two sides on geometry and identity only.
    //
    // react-grid-layout fires `onLayoutChange` once on mount, before the user
    // has touched anything, and `getLayoutUpdateHandler` normalises what it
    // reports — forcing `h: 3`, constraining `w`, and setting `static: false`.
    // The saved document was persisted without those normalisations, so a raw
    // `compare()` of the two reports a diff for a page nobody edited and Save
    // renders enabled until a reload happens to seed it differently. Reducing
    // both sides to the same shape keeps real edits (a moved, resized, added
    // or removed widget) visible while ignoring that normalisation.
    const normalise = (widgets: WidgetConfig[]) =>
      widgets.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }));

    const jsonPatch = compare(
      normalise((initialPageData?.layout || []) as WidgetConfig[]),
      normalise(filteredLayout || [])
    );

    return jsonPatch.length === 0;
  }, [initialPageData?.layout, layout]);

  const handleSave = async (updatedLayout?: WidgetConfig[]) => {
    await onSaveLayout({
      ...(initialPageData ??
        ({
          pageType: currentPageType ?? PageType.LandingPage,
        } as Page)),
      layout: getUniqueFilteredLayout(updatedLayout ?? layout),
    });
  };

  const widgets = useMemo(
    () =>
      layout
        .filter(
          (widget) =>
            widget.i !== LandingPageWidgetKeys.EMPTY_WIDGET_PLACEHOLDER
        )
        .map((widget) => (
          // Same handle the live page puts on its grid cell: the widgets share
          // one shell now, so the cell is the only per-widget node left to
          // carry the widget key. `id` stays the layout key — it has to be
          // unique per cell — while the test handle is the base key, which a
          // picker-added widget's `uniqueId` suffix would otherwise hide.
          <div
            data-grid={widget}
            data-testid={getMyDataWidgetBaseKey(widget.i)}
            id={widget.i}
            key={widget.i}>
            {getWidgetFromKey({
              currentLayout: layout,
              handleLayoutUpdate: handleLayoutUpdate,
              handleOpenAddWidgetModal: handleOpenCustomiseHomeModal,
              handlePlaceholderWidgetKey: handlePlaceholderWidgetKey,
              handleRemoveWidget: handleRemoveWidget,
              handleSaveLayout: handleSave,
              isEditView: true,
              personaName: getEntityName(personaDetails),
              widgetConfig: widget,
            })}
          </div>
        )),
    [
      layout,
      handleOpenCustomiseHomeModal,
      handlePlaceholderWidgetKey,
      handleRemoveWidget,
      handleLayoutUpdate,
      handleSave,
    ]
  );

  const handleBackgroundColorUpdate = async (color?: string) => {
    await onBackgroundColorUpdate?.(color);
  };

  const handleReset = useCallback(async () => {
    const newMainPanelLayout = getLandingPageLayoutWithEmptyWidgetPlaceholder(
      resolveLandingPageLayout()
    );
    setLayout(newMainPanelLayout);
    await handleBackgroundColorUpdate();
    await onSaveLayout();
  }, [handleBackgroundColorUpdate, onSaveLayout]);

  // call the hook to set the direction of the grid layout
  useGridLayoutDirection();

  useEffect(() => {
    onLayoutChange?.(getUniqueFilteredLayout(layout));
  }, [layout, onLayoutChange]);

  // react-grid-layout has known RTL issues, so its wrapper is pinned to ltr.
  // - verticalCompact: Packs widgets tightly without gaps
  // - preventCollision={false}: Enables automatic widget repositioning on collision
  // - useCSSTransforms: Uses CSS transforms for better performance during drag
  const grid = (
    <div className="grid-wrapper" dir="ltr">
      <ReactGridLayout
        useCSSTransforms
        verticalCompact
        className="grid-container layout"
        cols={customizeMyDataPageClassBase.landingPageMaxGridSize}
        compactType="horizontal"
        draggableHandle=".drag-widget-icon"
        isResizable={false}
        margin={[
          customizeMyDataPageClassBase.landingPageWidgetMargin,
          customizeMyDataPageClassBase.landingPageWidgetMargin,
        ]}
        maxRows={maxRows}
        preventCollision={false}
        rowHeight={customizeMyDataPageClassBase.landingPageRowHeight}
        onLayoutChange={handleLayoutUpdate}>
        {widgets}
      </ReactGridLayout>
    </div>
  );

  const widgetModal = isWidgetModalOpen && (
    <CustomiseHomeModal
      addedWidgetsList={addedWidgetsList}
      currentBackgroundColor={backgroundColor}
      defaultSelectedKey={CustomiseHomeModalSelectedKey.ALL_WIDGETS}
      handleAddWidget={handleMainPanelAddWidget}
      open={isWidgetModalOpen}
      placeholderWidgetKey={placeholderWidgetKey}
      onBackgroundColorUpdate={onBackgroundColorUpdate}
      onClose={handleCloseCustomiseHomeModal}
      onHomePage={false}
    />
  );

  if (embeddedMode) {
    return (
      <AdvanceSearchProvider isExplorePage={false} updateURL={false}>
        <Box direction="col" gap={5}>
          <Box align="center" gap={3} wrap="wrap">
            <FeaturedIcon
              color="brand"
              icon={LayoutGrid01}
              shape="square"
              size="sm"
              theme="light"
            />
            <Box className="tw:min-w-0 tw:flex-1" direction="col">
              <Typography
                as="h2"
                className="not-prose tw:m-0"
                size="text-md"
                weight="semibold">
                {t('label.home-widget-count', {
                  count: addedWidgetsList.length,
                })}
              </Typography>
              <Typography color="secondary" size="text-sm">
                {t('message.home-widgets-hint')}
              </Typography>
            </Box>
            <Button
              color="primary"
              data-testid="add-widget-button"
              iconLeading={Plus}
              size="sm"
              onPress={handleOpenCustomiseHomeModal}>
              {t('label.add-entity', { entity: t('label.widget') })}
            </Button>
          </Box>
          {grid}
        </Box>
        {widgetModal}
      </AdvanceSearchProvider>
    );
  }

  return (
    <NavigationBlocker enabled={!disableSave} onConfirm={handleSave}>
      <AdvanceSearchProvider isExplorePage={false} updateURL={false}>
        <PageLayoutV1
          className="p-box customise-my-data"
          pageTitle={t('label.customize-entity', {
            entity: t('label.landing-page'),
          })}>
          <CustomizablePageHeader
            disableSave={disableSave}
            personaName={getEntityName(personaDetails)}
            onAddWidget={handleOpenCustomiseHomeModal}
            onReset={handleReset}
            onSave={handleSave}
          />
          {grid}
        </PageLayoutV1>

        {widgetModal}
      </AdvanceSearchProvider>
    </NavigationBlocker>
  );
}

export default CustomizeMyData;
