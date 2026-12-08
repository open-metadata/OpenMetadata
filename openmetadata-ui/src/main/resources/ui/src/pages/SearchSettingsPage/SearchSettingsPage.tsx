/*
 *  Copyright 2025 Collate.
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
  Accordion,
  AccordionHeader,
  AccordionItem,
  AccordionPanel,
  Badge,
  Box,
  Button,
  Grid,
  Slider,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import Loader from '../../components/common/Loader/Loader';
import TitleBreadcrumb from '../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import FieldValueBoostDialog from '../../components/discovery/personal-space/Profile/tabs/platform-settings/search/FieldValueBoostDialog';
import ConfirmationModal from '../../components/Modals/ConfirmationModal/ConfirmationModal';
import PageHeader from '../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import FieldValueBoostList from '../../components/SearchSettings/FieldValueBoostList/FieldValueBoostList';
import { GlobalSettingItem } from '../../components/SearchSettings/GlobalSettingsItem/GlobalSettingsItem';
import TermBoostList from '../../components/SearchSettings/TermBoostList/TermBoostList';
import SettingItemCard from '../../components/Settings/SettingItemCard/SettingItemCard.component';
import { GlobalSettingsMenuCategory } from '../../constants/GlobalSettings.constants';
import { PAGE_HEADERS } from '../../constants/PageHeaders.constant';
import { globalSettings } from '../../constants/SearchSettings.constant';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import {
  FieldValueBoost,
  SearchSettings,
  TermBoost,
} from '../../generated/configuration/searchSettings';
import { Settings, SettingType } from '../../generated/settings/settings';
import { useAuth } from '../../hooks/authHooks';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import {
  getSettingsByType,
  restoreSettingsConfig,
  updateSettingsConfig,
} from '../../rest/settingConfigAPI';
import { getLayoutGutter } from '../../utils/common/layout.utils';
import { getSettingPageEntityBreadCrumb } from '../../utils/GlobalSettingsUtils';
import { getSettingsPathWithFqn } from '../../utils/RouterUtils';
import searchSettingsClassBase from '../../utils/SearchSettingsClassBase';
import { getSearchSettingCategories } from '../../utils/SearchSettingsUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { UpdateConfigParams } from './searchSettings.interface';
import { GLOBAL_SETTING_CARD_CLASS_NAME } from './SearchSettingsPage.constants';

interface SearchBoostsSectionProps {
  searchConfig?: SearchSettings;
  isUpdating: boolean;
  isLoading: boolean;
  showNewTermBoost: boolean;
  showFieldValueBoostModal: boolean;
  termBoostsChanged: boolean;
  onSaveTermBoost: (e: React.MouseEvent<HTMLButtonElement>) => void;
  onAddNewTermBoost: (e: React.MouseEvent<HTMLButtonElement>) => void;
  onDeleteTermBoost: (value: string) => void;
  onTermBoostChange: (newTermBoost: TermBoost) => void;
  onAddFieldValueBoost: (e: React.MouseEvent<HTMLButtonElement>) => void;
  onDeleteFieldValueBoost: (fieldName: string) => Promise<void>;
  onEditFieldValueBoost: (boost: FieldValueBoost) => void;
}

const SearchBoostsSection = ({
  searchConfig,
  isUpdating,
  isLoading,
  showNewTermBoost,
  showFieldValueBoostModal,
  termBoostsChanged,
  onSaveTermBoost,
  onAddNewTermBoost,
  onDeleteTermBoost,
  onTermBoostChange,
  onAddFieldValueBoost,
  onDeleteFieldValueBoost,
  onEditFieldValueBoost,
}: SearchBoostsSectionProps) => {
  const { t } = useTranslation();

  return (
    <Box
      className="layout-row boosts-section m-t-lg"
      style={getLayoutGutter(0, 16)}
      wrap="wrap">
      <Accordion className="w-full search-settings-collapse tw:bg-transparent">
        <AccordionItem className="term-boost-panel" id="1" key="1">
          <Box align="center" className="tw:w-full" gap={2}>
            {/* The core header's flex child is its heading wrapper, so give
                the wrapper the remaining width and the whole row toggles. */}
            <div className="tw:min-w-0 tw:flex-1">
              <AccordionHeader>
                <Box
                  className="layout-row d-flex items-center justify-between w-full"
                  wrap="wrap">
                  <Box className="layout-column d-flex items-center gap-4">
                    <Typography className="text-sm font-semibold m-0 tw:text-primary">
                      {t('label.term-boost')}
                    </Typography>
                    <Badge
                      className="count-label"
                      color="brand"
                      size="sm"
                      type="pill-color">
                      {searchConfig?.globalSettings?.termBoosts?.length ?? 0}
                    </Badge>
                  </Box>
                </Box>
              </AccordionHeader>
            </div>
            <Box className="tw:ms-auto tw:pe-4">
              <Box className="layout-column d-flex items-center gap-2">
                <Button
                  color="secondary"
                  data-testid="term-boost-save-btn"
                  isDisabled={!termBoostsChanged}
                  onClick={onSaveTermBoost}>
                  {t('label.save')}
                </Button>
                <Button
                  color="primary"
                  data-testid="term-boost-add-btn"
                  iconLeading={Plus}
                  isDisabled={isUpdating || showNewTermBoost}
                  onClick={onAddNewTermBoost}>
                  {t('label.add')}
                </Button>
              </Box>
            </Box>
          </Box>
          <AccordionPanel>
            <Grid.Item className="layout-column" span={24}>
              <TermBoostList
                handleDeleteTermBoost={onDeleteTermBoost}
                handleTermBoostChange={onTermBoostChange}
                showNewTermBoost={showNewTermBoost}
                termBoosts={searchConfig?.globalSettings?.termBoosts ?? []}
              />
            </Grid.Item>
          </AccordionPanel>
        </AccordionItem>
        <AccordionItem className="field-value-boost-panel" id="2" key="2">
          <Box align="center" className="tw:w-full" gap={2}>
            {/* The core header's flex child is its heading wrapper, so give
                the wrapper the remaining width and the whole row toggles. */}
            <div className="tw:min-w-0 tw:flex-1">
              <AccordionHeader>
                <Box
                  className="layout-row d-flex items-center justify-between w-full"
                  wrap="wrap">
                  <Box className="layout-column d-flex items-center gap-4">
                    <Typography className="text-sm font-semibold m-0 tw:text-primary">
                      {t('label.field-value-boost')}
                    </Typography>
                    <Badge
                      className="count-label"
                      color="brand"
                      size="sm"
                      type="pill-color">
                      {searchConfig?.globalSettings?.fieldValueBoosts?.length ??
                        0}
                    </Badge>
                  </Box>
                </Box>
              </AccordionHeader>
            </div>
            <Box className="tw:ms-auto tw:pe-4">
              <Box className="layout-column d-flex items-center gap-2">
                <Button
                  color="secondary"
                  data-testid="add-field-value-boost-btn"
                  iconLeading={Plus}
                  isDisabled={isUpdating || showFieldValueBoostModal}
                  onClick={onAddFieldValueBoost}>
                  {t('label.add')}
                </Button>
              </Box>
            </Box>
          </Box>
          <AccordionPanel>
            <Box className="layout-row p-t-sm w-full" wrap="wrap">
              <div className="field-value-boost-table-container tw:w-full tw:overflow-x-auto">
                <FieldValueBoostList
                  dataTestId="field-value-boost-table"
                  fieldValueBoosts={
                    searchConfig?.globalSettings?.fieldValueBoosts ?? []
                  }
                  handleDeleteFieldValueBoost={onDeleteFieldValueBoost}
                  handleEditFieldValueBoost={onEditFieldValueBoost}
                  isLoading={isLoading}
                />
              </div>
            </Box>
          </AccordionPanel>
        </AccordionItem>
      </Accordion>
    </Box>
  );
};

// Installs that predate the setting have no stored value, and they index columns.
const isColumnIndexingEnabled = (searchConfig?: SearchSettings) =>
  searchConfig?.globalSettings?.enableColumnIndexing ?? true;

const SearchSettingsPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { permissions } = usePermissionProvider();
  const { isAdminUser } = useAuth();
  const { setAppPreferences, appPreferences } = useApplicationStore();

  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [searchConfig, setSearchConfig] = useState<SearchSettings>();
  const [isUpdating, setIsUpdating] = useState<boolean>(false);
  const [showNewTermBoost, setShowNewTermBoost] = useState<boolean>(false);
  const [termBoostsChanged, setTermBoostsChanged] = useState<boolean>(false);
  const [showFieldValueBoostModal, setShowFieldValueBoostModal] =
    useState<boolean>(false);
  const [selectedFieldValueBoost, setSelectedFieldValueBoost] = useState<
    FieldValueBoost | undefined
  >();
  const [hybridWeightsChanged, setHybridWeightsChanged] =
    useState<boolean>(false);
  const [showResetModal, setShowResetModal] = useState<boolean>(false);
  const [showDisableColumnIndexingModal, setShowDisableColumnIndexingModal] =
    useState<boolean>(false);

  const settingCategoryData = useMemo(
    () => getSearchSettingCategories(permissions, isAdminUser ?? false),
    [permissions, isAdminUser]
  );

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () =>
      getSettingPageEntityBreadCrumb(
        GlobalSettingsMenuCategory.PREFERENCES,
        t('label.search')
      ),
    [t]
  );

  const showHybridSearchWeights = useMemo(
    () => searchSettingsClassBase.showHybridSearchWeights(),
    []
  );

  const fieldValueBoostOptions = useMemo(
    () =>
      searchConfig?.allowedFieldValueBoosts?.[0]?.fields?.map(
        (field) => field.name
      ) ?? [],
    [searchConfig]
  );

  const fetchSearchConfig = async () => {
    try {
      setIsLoading(true);

      const configValue = await getSettingsByType(SettingType.SearchSettings);
      setSearchConfig(configValue as SearchSettings);
      setAppPreferences({
        ...appPreferences,
        searchConfig: configValue as SearchSettings,
      });
      setTermBoostsChanged(false);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  const handleUpdateSearchConfig = async ({
    enabled,
    field,
    value,
    successMessage,
  }: UpdateConfigParams = {}) => {
    try {
      setIsUpdating(true);
      if (!searchConfig) {
        return;
      }

      const configData = {
        config_type: SettingType.SearchSettings,
        config_value: {
          ...searchConfig,
          globalSettings: {
            ...searchConfig.globalSettings,
            ...(enabled === undefined
              ? { [field as PropertyKey]: value }
              : { [field ?? 'enableAccessControl']: enabled }),
          },
        },
      };

      const { data } = await updateSettingsConfig(configData as Settings);
      const updatedSearchConfig = data.config_value as SearchSettings;

      setSearchConfig(updatedSearchConfig);
      setAppPreferences({
        ...appPreferences,
        searchConfig: updatedSearchConfig,
      });

      if (field === 'termBoosts') {
        setTermBoostsChanged(false);
      }

      showSuccessToast(
        successMessage ??
          t('server.update-entity-success', {
            entity: t('label.search-setting-plural'),
          })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsUpdating(false);
    }
  };

  // Turning column indexing off deletes the column index, so it waits for a confirmation.
  const handleColumnIndexingToggle = () => {
    if (isColumnIndexingEnabled(searchConfig)) {
      setShowDisableColumnIndexingModal(true);
    } else {
      void handleUpdateSearchConfig({
        enabled: true,
        field: 'enableColumnIndexing',
        successMessage: t('message.column-indexing-enabled-reindex'),
      });
    }
  };

  const handleDisableColumnIndexing = async () => {
    await handleUpdateSearchConfig({
      enabled: false,
      field: 'enableColumnIndexing',
    });
    setShowDisableColumnIndexingModal(false);
  };

  const handleResetToDefault = async () => {
    try {
      setIsUpdating(true);
      await restoreSettingsConfig(SettingType.SearchSettings);
      await fetchSearchConfig();
      showSuccessToast(
        t('server.update-entity-success', {
          entity: t('label.search-setting-plural'),
        })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsUpdating(false);
      setShowResetModal(false);
    }
  };

  // Term Boost
  const handleAddNewTermBoost = (e: React.MouseEvent<HTMLButtonElement>) => {
    e.stopPropagation();
    setShowNewTermBoost(true);
  };

  const handleTermBoostChange = (newTermBoost: TermBoost) => {
    if (!searchConfig || !newTermBoost.value || !newTermBoost.boost) {
      return;
    }

    const termBoosts = [...(searchConfig.globalSettings?.termBoosts || [])];
    const existingIndex = termBoosts.findIndex(
      (tb) => tb.value === newTermBoost.value
    );

    if (existingIndex >= 0) {
      termBoosts[existingIndex] = newTermBoost;
    } else {
      termBoosts.push(newTermBoost);
    }

    const updatedConfig = {
      ...searchConfig,
      globalSettings: {
        ...searchConfig.globalSettings,
        termBoosts,
      },
    };

    setSearchConfig(updatedConfig);
    setShowNewTermBoost(false);
    setTermBoostsChanged(true);
  };

  const handleSaveTermBoost = (e: React.MouseEvent<HTMLButtonElement>) => {
    e.stopPropagation();
    if (!searchConfig) {
      return;
    }
    const termBoosts = searchConfig.globalSettings?.termBoosts ?? [];
    handleUpdateSearchConfig({
      field: 'termBoosts',
      value: termBoosts,
    });
    setShowNewTermBoost(false);
    setTermBoostsChanged(false);
  };

  const handleDeleteTermBoost = (value: string) => {
    if (!searchConfig || !value) {
      setShowNewTermBoost(false);

      return;
    }

    const termBoosts =
      searchConfig.globalSettings?.termBoosts?.filter(
        (tb) => tb.value !== value
      ) || [];

    handleUpdateSearchConfig({
      field: 'termBoosts',
      value: termBoosts,
    });
    setTermBoostsChanged(false);
  };

  // Field Value Boost

  const handleAddFieldValueBoost = (e: React.MouseEvent<HTMLButtonElement>) => {
    e.stopPropagation();
    setSelectedFieldValueBoost(undefined);
    setShowFieldValueBoostModal(true);
  };

  const handleEditFieldValueBoost = (boost: FieldValueBoost) => {
    setSelectedFieldValueBoost(boost);
    setShowFieldValueBoostModal(true);
  };

  const handleSaveFieldValueBoost = async (values: FieldValueBoost) => {
    if (!searchConfig) {
      return;
    }
    const fieldValueBoosts = [
      ...(searchConfig.globalSettings?.fieldValueBoosts || []),
    ];
    const existingIndex = fieldValueBoosts.findIndex(
      (boost) => boost.field === values.field
    );

    if (existingIndex >= 0) {
      fieldValueBoosts[existingIndex] = values;
    } else {
      fieldValueBoosts.push(values);
    }

    await handleUpdateSearchConfig({
      field: 'fieldValueBoosts',
      value: fieldValueBoosts,
    });

    setShowFieldValueBoostModal(false);
    setSelectedFieldValueBoost(undefined);
  };

  const handleDeleteFieldValueBoost = async (fieldName: string) => {
    if (!searchConfig) {
      return;
    }
    const fieldValueBoosts =
      searchConfig.globalSettings?.fieldValueBoosts?.filter(
        (boost) => boost.field !== fieldName
      ) || [];

    await handleUpdateSearchConfig({
      field: 'fieldValueBoosts',
      value: fieldValueBoosts,
    });
  };

  const handleViewDetailClick = (key: string) => {
    const [category, option, entity] = key.split('.');
    navigate(getSettingsPathWithFqn(category, option, entity));
  };

  useEffect(() => {
    fetchSearchConfig();
  }, []);

  const onHybridWeightSave = async () => {
    if (!searchConfig) {
      return;
    }
    const semanticWeight = searchConfig.globalSettings?.semanticWeight ?? 0.4;
    const keywordWeight = Math.round((1 - semanticWeight) * 10) / 10;
    try {
      setIsUpdating(true);
      const configData = {
        config_type: SettingType.SearchSettings,
        config_value: {
          ...searchConfig,
          globalSettings: {
            ...searchConfig.globalSettings,
            semanticWeight,
            keywordWeight,
          },
        },
      };
      const { data } = await updateSettingsConfig(configData as Settings);
      const updatedConfig = data.config_value as SearchSettings;
      setSearchConfig(updatedConfig);
      setAppPreferences({
        ...appPreferences,
        searchConfig: updatedConfig,
      });
      setHybridWeightsChanged(false);
      showSuccessToast(
        t('server.update-entity-success', {
          entity: t('label.search-setting-plural'),
        })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsUpdating(false);
    }
  };

  if (isLoading) {
    return <Loader />;
  }

  return (
    <PageLayoutV1
      className="search-settings tw:bg-utility-gray-blue-50"
      mainContainerClassName="p-t-0"
      pageTitle={t('label.search')}>
      <Grid
        className="layout-row layout-grid p-md settings-row m-0 tw:rounded-xl tw:border tw:border-secondary tw:bg-surface"
        style={getLayoutGutter(0, 16)}>
        <Grid.Item className="layout-column" span={24}>
          <TitleBreadcrumb titleLinks={breadcrumbs} />
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <PageHeader
            data={{
              header: t(PAGE_HEADERS.SEARCH_SETTINGS.header),
              subHeader: t(PAGE_HEADERS.SEARCH_SETTINGS.subHeader),
            }}
          />
        </Grid.Item>
      </Grid>
      <Grid
        className="layout-row layout-grid p-md settings-row m-x-0 tw:mt-4.5 tw:mb-6 tw:rounded-xl tw:border tw:border-secondary tw:bg-surface"
        style={getLayoutGutter(0, 16)}>
        <Grid.Item className="layout-column" span={24}>
          <Box
            align="center"
            className="layout-row"
            justify="between"
            wrap="wrap">
            <Typography
              as="h5"
              className="text-sm font-semibold m-b-0"
              size="text-md"
              weight="semibold">
              {t('label.global-setting-plural')}
            </Typography>
            {isAdminUser && (
              <Button
                color="secondary"
                data-testid="reset-search-settings-btn"
                isDisabled={isUpdating}
                onClick={() => setShowResetModal(true)}>
                {t('label.reset')}
              </Button>
            )}
          </Box>
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Box
            className="layout-row p-x-xs global-settings-cards-container tw:-mx-2.5 tw:-mt-2.5 tw:mb-2 tw:gap-5"
            wrap="wrap">
            <Box className={GLOBAL_SETTING_CARD_CLASS_NAME}>
              <Typography
                className="global-setting-card__content tw:mr-4 tw:min-w-0 tw:flex-1"
                weight="medium">
                {t('label.enable-roles-polices-in-search')}
              </Typography>
              <Toggle
                className="m-l-xlg global-setting-card__action tw:shrink-0"
                data-testid="enable-roles-polices-in-search-switch"
                isDisabled={isUpdating}
                isSelected={Boolean(
                  searchConfig?.globalSettings?.enableAccessControl
                )}
                onChange={() =>
                  handleUpdateSearchConfig({
                    enabled: !searchConfig?.globalSettings?.enableAccessControl,
                    field: 'enableAccessControl',
                  })
                }
              />
            </Box>
            <Box className={GLOBAL_SETTING_CARD_CLASS_NAME}>
              <Typography
                className="global-setting-card__content tw:mr-4 tw:min-w-0 tw:flex-1"
                weight="medium">
                {t('label.enable-entity', {
                  entity: t('label.column-indexing'),
                })}
              </Typography>
              <Toggle
                aria-label={t('label.enable-entity', {
                  entity: t('label.column-indexing'),
                })}
                className="global-setting-card__action tw:ml-12 tw:shrink-0"
                data-testid="enable-column-indexing-switch"
                isDisabled={isUpdating}
                isSelected={isColumnIndexingEnabled(searchConfig)}
                onChange={handleColumnIndexingToggle}
              />
            </Box>
            {globalSettings.map(({ key, label, max, min }) => (
              <Box className={GLOBAL_SETTING_CARD_CLASS_NAME} key={key}>
                <GlobalSettingItem
                  label={t(label)}
                  max={max}
                  min={min}
                  value={searchConfig?.globalSettings?.[key] ?? 0}
                  onUpdate={(value) =>
                    handleUpdateSearchConfig({
                      field: key,
                      value,
                    })
                  }
                />
              </Box>
            ))}
          </Box>
          {showHybridSearchWeights && (
            <Grid className="layout-row layout-grid p-x-xs m-t-lg">
              <Grid.Item className="layout-column" span={24}>
                <Box
                  align="center"
                  className="layout-row"
                  justify="between"
                  wrap="wrap">
                  <Typography
                    as="h5"
                    className="text-sm font-semibold m-b-0"
                    size="text-md"
                    weight="semibold">
                    {t('label.hybrid-search-weight-plural')}
                  </Typography>
                  <Button
                    color="primary"
                    data-testid="hybrid-weights-save-btn"
                    isDisabled={!hybridWeightsChanged || isUpdating}
                    isLoading={isUpdating}
                    onClick={onHybridWeightSave}>
                    {t('label.save')}
                  </Button>
                </Box>
              </Grid.Item>
              <Grid.Item className="layout-column" span={24}>
                <Box
                  align="center"
                  className="layout-row p-y-xs"
                  style={getLayoutGutter(16)}
                  wrap="wrap">
                  <Box
                    className="layout-column tw:block"
                    style={{ flex: '0 0 100px' }}>
                    <Typography>
                      {t('label.keyword')}:{' '}
                      {(
                        1 -
                        (searchConfig?.globalSettings?.semanticWeight ?? 0.4)
                      ).toFixed(1)}
                    </Typography>
                  </Box>
                  <Box
                    className="layout-column tw:block"
                    style={{ flex: 'auto' }}>
                    <Slider
                      aria-label={t('label.value')}
                      isDisabled={isUpdating}
                      maxValue={1}
                      minValue={0}
                      step={0.1}
                      value={
                        searchConfig?.globalSettings?.semanticWeight ?? 0.4
                      }
                      onChange={(value) => {
                        const val = Array.isArray(value) ? value[0] : value;
                        if (!searchConfig) {
                          return;
                        }
                        setSearchConfig({
                          ...searchConfig,
                          globalSettings: {
                            ...searchConfig.globalSettings,
                            semanticWeight: val,
                            keywordWeight: Math.round((1 - val) * 10) / 10,
                          },
                        });
                        setHybridWeightsChanged(true);
                      }}
                    />
                  </Box>
                  <Box
                    className="layout-column tw:block"
                    style={{ flex: '0 0 100px' }}>
                    <Typography>
                      {t('label.semantic')}:{' '}
                      {(
                        searchConfig?.globalSettings?.semanticWeight ?? 0.4
                      ).toFixed(1)}
                    </Typography>
                  </Box>
                </Box>
              </Grid.Item>
            </Grid>
          )}
          <SearchBoostsSection
            isLoading={isLoading}
            isUpdating={isUpdating}
            searchConfig={searchConfig}
            showFieldValueBoostModal={showFieldValueBoostModal}
            showNewTermBoost={showNewTermBoost}
            termBoostsChanged={termBoostsChanged}
            onAddFieldValueBoost={handleAddFieldValueBoost}
            onAddNewTermBoost={handleAddNewTermBoost}
            onDeleteFieldValueBoost={handleDeleteFieldValueBoost}
            onDeleteTermBoost={handleDeleteTermBoost}
            onEditFieldValueBoost={handleEditFieldValueBoost}
            onSaveTermBoost={handleSaveTermBoost}
            onTermBoostChange={handleTermBoostChange}
          />
        </Grid.Item>
      </Grid>

      <Grid
        className="layout-row layout-grid p-b-md m-x-0"
        style={getLayoutGutter(16, 16)}>
        {settingCategoryData?.map((data, index) => (
          <Grid.Item
            className="layout-column tw:col-span-24 tw:min-[576px]:col-span-24 tw:min-[768px]:col-span-12 tw:min-[992px]:col-span-8"
            key={data.key}>
            <SettingItemCard
              data={data}
              index={index}
              onClick={handleViewDetailClick}
            />
          </Grid.Item>
        ))}
      </Grid>
      {showFieldValueBoostModal && (
        <FieldValueBoostDialog
          boost={selectedFieldValueBoost}
          fieldOptions={fieldValueBoostOptions}
          onClose={() => {
            setShowFieldValueBoostModal(false);
            setSelectedFieldValueBoost(undefined);
          }}
          onSave={handleSaveFieldValueBoost}
        />
      )}
      {showResetModal && (
        <ConfirmationModal
          bodyText={t('message.reset-search-settings-confirmation')}
          cancelText={t('label.cancel')}
          confirmText={t('label.reset')}
          header={t('label.reset')}
          isLoading={isUpdating}
          visible={showResetModal}
          onCancel={() => setShowResetModal(false)}
          onConfirm={handleResetToDefault}
        />
      )}
      <ConfirmationModal
        bodyText={t('message.disable-column-indexing-confirmation')}
        cancelText={t('label.cancel')}
        confirmText={t('label.disable')}
        header={t('label.column-indexing')}
        isLoading={isUpdating}
        visible={showDisableColumnIndexingModal}
        onCancel={() => setShowDisableColumnIndexingModal(false)}
        onConfirm={handleDisableColumnIndexing}
      />
    </PageLayoutV1>
  );
};

export default SearchSettingsPage;
