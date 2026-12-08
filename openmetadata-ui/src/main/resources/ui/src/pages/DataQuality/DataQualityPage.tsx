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
  Card,
  Dropdown,
  Tabs,
} from '@openmetadata/ui-core-components';
import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useParams } from 'react-router-dom';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import TabsLabel from '../../components/common/TabsLabel/TabsLabel.component';
import TestCaseFormDrawer from '../../components/DataQuality/AddDataQualityTest/components/TestCaseFormDrawer';
import BundleSuiteFormDrawer from '../../components/DataQuality/BundleSuiteForm/BundleSuiteFormDrawer';
import { useEntityExportModalProvider } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import PageHeader from '../../components/PageHeader/PageHeader.component';
import { LEARNING_PAGE_IDS } from '../../constants/Learning.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { TestCase } from '../../generated/tests/testCase';
import { TestSuite } from '../../generated/tests/testSuite';
import { withPageLayout } from '../../hoc/withPageLayout';
import { useTabSearchMemory } from '../../hooks/observability/data-quality/useTabSearchMemory';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { getRenderedActiveTab } from '../../utils/CustomizePage/CustomizePageEntityTabUtils';
import observabilityRouterClassBase from '../../utils/ObservabilityRouterClassBase';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import './data-quality-page.less';
import DataQualityClassBase from './DataQualityClassBase';
import { DataQualityPageTabs } from './DataQualityPage.interface';
import DataQualityProvider from './DataQualityProvider';

const DataQualityPage = () => {
  const { tab: routeTab = DataQualityClassBase.getDefaultActiveTab() } =
    useParams<{ tab?: DataQualityPageTabs }>();
  const navigate = useNavigate();
  const location = useCustomLocation();
  const { t } = useTranslation();
  const { permissions } = usePermissionProvider();
  const { showModal } = useEntityExportModalProvider();
  const { testSuite: testSuitePermission, testCase: testCasePermission } =
    permissions;
  // The dashboard shows aggregates, not a list the API filters per row, so it
  // keeps the resource-level view check the route used to apply.
  const canViewDashboard = getDerivedPermissionFlags(
    testSuitePermission ?? DEFAULT_ENTITY_PERMISSION
  ).hasViewAccess;

  // Add state for modal open/close
  const [isTestCaseModalOpen, setIsTestCaseModalOpen] = useState(false);
  const [isBundleSuiteModalOpen, setIsBundleSuiteModalOpen] = useState(false);

  const handleOpenTestCaseModal = useCallback(() => {
    setIsTestCaseModalOpen(true);
  }, []);

  const handleCloseTestCaseModal = () => {
    setIsTestCaseModalOpen(false);
  };

  const handleOpenBundleSuiteModal = useCallback(() => {
    setIsBundleSuiteModalOpen(true);
  }, []);

  const handleCloseBundleSuiteModal = () => {
    setIsBundleSuiteModalOpen(false);
  };

  const handleBundleSuiteSuccess = (testSuite: TestSuite) => {
    if (testSuite.fullyQualifiedName) {
      navigate(
        observabilityRouterClassBase.getTestSuitePath(
          testSuite.fullyQualifiedName
        )
      );
    }
  };

  const addButtonContent = useMemo(() => {
    // Since we will be checking permissions during test case creation, based on table ownership and
    // test case creation rights
    const btn = [
      {
        label: t('label.test-case'),
        key: '1',
        onClick: handleOpenTestCaseModal,
      },
    ];

    if (testSuitePermission?.Create) {
      btn.push({
        label: t('label.bundle-suite'),
        key: '2',
        onClick: handleOpenBundleSuiteModal,
      });
    }

    return btn;
  }, [permissions]);

  const menuItems = useMemo(() => {
    const data = DataQualityClassBase.getDataQualityTab();

    return data.map((value) => {
      const Component = value.component;

      return {
        key: value.key,
        label: <TabsLabel id={value.key} name={value.label} />,
        children: <Component />,
      };
    });
  }, []);

  // A stale or unknown route tab falls back to a rendered tab; the toolbar must
  // follow the same tab as the panel.
  const activeTab = getRenderedActiveTab(
    menuItems,
    routeTab,
    DataQualityClassBase.getDefaultActiveTab()
  );

  const exportDataQualityDashboardButton = useMemo(
    () =>
      DataQualityClassBase.getExportDataQualityDashboardButton(
        activeTab,
        showModal
      ),
    [activeTab, showModal]
  );

  const getTabSearch = useTabSearchMemory(activeTab, location.search);

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      const targetTab = activeKey as DataQualityPageTabs;

      void navigate({
        pathname:
          observabilityRouterClassBase.getDataQualityPagePath(targetTab),
        search: getTabSearch(targetTab),
      });
    }
  };

  const handleFormSubmit = (testCase: TestCase) => {
    if (testCase.fullyQualifiedName) {
      navigate(
        observabilityRouterClassBase.getTestCaseDetailPagePath(
          testCase.fullyQualifiedName
        )
      );
    }
  };

  const createActions = useMemo(
    () => ({
      onAddTestCase: handleOpenTestCaseModal,
      onAddBundleSuite: handleOpenBundleSuiteModal,
      canCreateTestCase: Boolean(testCasePermission?.Create),
      canCreateBundleSuite: Boolean(testSuitePermission?.Create),
    }),
    [
      handleOpenTestCaseModal,
      handleOpenBundleSuiteModal,
      testCasePermission?.Create,
      testSuitePermission?.Create,
    ]
  );

  return (
    <DataQualityProvider createActions={createActions}>
      <Box
        className="data-quality-page m-b-md"
        data-testid="data-insight-container"
        direction="col"
        gap={4}>
        <Card>
          <Card.Content>
            <Box>
              <div className="tw:w-2/3">
                <PageHeader
                  data={{
                    header: t('label.data-quality'),
                    subHeader: t('message.page-sub-header-for-data-quality'),
                  }}
                  learningPageId={LEARNING_PAGE_IDS.DATA_QUALITY}
                />
              </div>

              <Box className="tw:w-1/3" justify="end">
                {activeTab === DataQualityPageTabs.TEST_SUITES &&
                  testSuitePermission?.Create && (
                    <Button
                      data-testid="add-test-suite-btn"
                      size="sm"
                      onPress={handleOpenBundleSuiteModal}>
                      {t('label.add-a-entity', {
                        entity: t('label.bundle-suite'),
                      })}
                    </Button>
                  )}
                {activeTab === DataQualityPageTabs.TEST_CASES && (
                  <Button
                    data-testid="add-test-case-btn"
                    size="sm"
                    onPress={handleOpenTestCaseModal}>
                    {t('label.add-a-entity', {
                      entity: t('label.test-case'),
                    })}
                  </Button>
                )}
                {exportDataQualityDashboardButton}

                {activeTab === DataQualityPageTabs.DASHBOARD &&
                  !isEmpty(addButtonContent) && (
                    <Dropdown.Root>
                      <Button
                        className="m-l-md"
                        data-testid="data-quality-add-button-menu"
                        iconTrailing={ChevronDown}
                        size="sm">
                        {t('label.add')}
                      </Button>
                      <Dropdown.Popover className="tw:w-auto">
                        <Dropdown.Menu
                          aria-label={t('label.add')}
                          selectionMode="none">
                          {addButtonContent.map((item) => (
                            <Dropdown.Item
                              id={item.key}
                              key={item.key}
                              onAction={item.onClick}>
                              {item.label}
                            </Dropdown.Item>
                          ))}
                        </Dropdown.Menu>
                      </Dropdown.Popover>
                    </Dropdown.Root>
                  )}
              </Box>
            </Box>
          </Card.Content>
        </Card>
        <Tabs
          className="tw:gap-3"
          data-testid="tabs"
          selectedKey={activeTab}
          onSelectionChange={(key) => handleTabChange(String(key))}>
          <Tabs.List size="sm" type="underline" variant="card">
            {menuItems.map(({ key, label }) => (
              <Tabs.Item id={key} key={key}>
                {label}
              </Tabs.Item>
            ))}
          </Tabs.List>
          {menuItems.map(({ key, children }) => (
            <Tabs.Panel id={key} key={key}>
              {key === DataQualityPageTabs.DASHBOARD && !canViewDashboard ? (
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <PermissionPlaceholder
                    data-testid="permission-error-placeholder"
                    permissionValue={t('label.view-entity', {
                      entity: t('label.data-quality'),
                    })}
                  />
                </div>
              ) : (
                children
              )}
            </Tabs.Panel>
          ))}
        </Tabs>
      </Box>
      <TestCaseFormDrawer
        open={isTestCaseModalOpen}
        onClose={handleCloseTestCaseModal}
        onFormSubmit={handleFormSubmit}
      />
      <BundleSuiteFormDrawer
        open={isBundleSuiteModalOpen}
        onClose={handleCloseBundleSuiteModal}
        onSuccess={handleBundleSuiteSuccess}
      />
    </DataQualityProvider>
  );
};

export default withPageLayout(DataQualityPage);
