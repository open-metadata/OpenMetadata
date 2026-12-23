/*
 *  Copyright 2024 Collate.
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
import { Grid } from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../utils/common/layout.utils';

import { kebabCase, omit } from 'lodash';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { NavigationBlocker } from '../../components/common/NavigationBlocker/NavigationBlocker';
import { CustomizeTabWidget } from '../../components/Customization/CustomizeTabWidget/CustomizeTabWidget';
import { DataAssetsHeader } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import { CustomizablePageHeader } from '../../components/MyData/CustomizableComponents/CustomizablePageHeader/CustomizablePageHeader';
import { CustomizeMyDataProps } from '../../components/MyData/CustomizableComponents/CustomizeMyData/CustomizeMyData.interface';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../enums/entity.enum';
import { Table } from '../../generated/entity/data/table';
import { EntityHeader, Page, PageType } from '../../generated/system/ui/page';
import { useGridLayoutDirection } from '../../hooks/useGridLayoutDirection';
import { getDummyDataByPage } from '../../utils/CustomizePage/CustomizePageDispatchUtils';
import { asyncNoop } from '../../utils/CustomizePage/CustomizePageWidgetUtils';
import { isSameDetailsPageLayout } from '../../utils/CustomizePage/GridLayoutDragUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { useCustomizeStore } from '../CustomizablePage/CustomizeStore';
import './customize-details-page.less';
import { PageTypeToEntityTypeMap } from './CustomizeDetailPage.interface';

export const CustomizeDetailsPage = ({
  personaDetails,
  onSaveLayout,
  embeddedMode,
}: CustomizeMyDataProps) => {
  const { t } = useTranslation();
  const { currentPage, currentPageType, getPage, updateCurrentPage } =
    useCustomizeStore();

  const handleReset = useCallback(async () => {
    await onSaveLayout();
  }, [onSaveLayout]);

  const handleEntityHeaderChange = useCallback(
    (entityHeader?: EntityHeader) => {
      const page = omit(
        currentPage ?? ({ pageType: currentPageType } as Page),
        'entityHeader'
      );

      updateCurrentPage(entityHeader ? { ...page, entityHeader } : page);
    },
    [currentPage, currentPageType, updateCurrentPage]
  );

  const handleSave = async () => {
    await onSaveLayout(currentPage ?? ({ pageType: currentPageType } as Page));
  };

  const entityDummyData = getDummyDataByPage(
    currentPageType as PageType
  ) as unknown;

  // call the hook to set the direction of the grid layout
  useGridLayoutDirection();

  // Disable save if there are no diffs between original and edited page
  const disableSave = useMemo(() => {
    if (!currentPageType) {
      return true;
    }

    const originalPage =
      getPage(currentPageType) ?? ({ pageType: currentPageType } as Page);
    const editedPage = (currentPage ??
      ({ pageType: currentPageType } as Page)) as Page;

    return isSameDetailsPageLayout(originalPage, editedPage);
  }, [currentPageType, currentPage, getPage]);

  if (!currentPageType) {
    return null;
  }

  const isReadOnly = embeddedMode === 'preview';
  const pageBody = (
    <>
      <Grid.Item className="layout-column" span={24}>
        <DataAssetsHeader
          isCustomizedView
          dataAsset={entityDummyData as Table}
          entityHeader={currentPage?.entityHeader}
          entityType={
            PageTypeToEntityTypeMap[currentPageType] as EntityType.TABLE
          }
          permissions={{} as OperationPermission}
          personaName={getEntityName(personaDetails)}
          onDisplayNameUpdate={asyncNoop}
          onEntityHeaderChange={
            isReadOnly ? undefined : handleEntityHeaderChange
          }
          onOwnerUpdate={asyncNoop}
          onRestoreDataAsset={async () => true}
          onTierUpdate={asyncNoop}
          onUpdateRetentionPeriod={asyncNoop}
        />
      </Grid.Item>
      {/* It will render cols inside the row */}
      <CustomizeTabWidget isReadOnly={isReadOnly} />
    </>
  );

  if (embeddedMode) {
    return <Grid rowGap="5">{pageBody}</Grid>;
  }

  return (
    <NavigationBlocker enabled={!disableSave} onConfirm={handleSave}>
      <PageLayoutV1
        className="bg-grey"
        pageTitle={t('label.customize-entity', {
          entity: t('label.' + kebabCase(currentPageType)),
        })}>
        <Grid
          className="layout-row layout-grid customize-details-page"
          style={getLayoutGutter(0, 20)}>
          <Grid.Item className="layout-column" span={24}>
            <CustomizablePageHeader
              disableSave={disableSave}
              personaName={getEntityName(personaDetails)}
              onReset={handleReset}
              onSave={handleSave}
            />
          </Grid.Item>
          {pageBody}
        </Grid>
      </PageLayoutV1>
    </NavigationBlocker>
  );
};
