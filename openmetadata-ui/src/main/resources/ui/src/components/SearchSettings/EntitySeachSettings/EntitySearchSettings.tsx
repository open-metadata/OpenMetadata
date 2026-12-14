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
  Grid,
  NumberInput,
  Select,
  Toggle,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty, omit, startCase } from 'lodash';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ENTITY_PATH } from '../../../constants/constants';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../../../constants/GlobalSettings.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import {
  AllowedFieldField,
  AllowedFieldValueBoostField,
  AllowedSearchFields,
  AssetTypeConfiguration,
  BoostMode,
  FieldBoost,
  FieldValueBoost,
  RankingConfiguration,
  RankingStage,
  ScoreMode,
  SearchFieldMatchType as MatchType,
  SearchSettings,
  TermBoost,
} from '../../../generated/configuration/searchSettings';
import { CustomProperty } from '../../../generated/entity/type';
import { Settings, SettingType } from '../../../generated/settings/settings';
import { useAuth } from '../../../hooks/authHooks';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { EntitySearchSettingsState } from '../../../pages/SearchSettingsPage/searchSettings.interface';
import { getCustomPropertiesByEntityType } from '../../../rest/metadataTypeAPI';
import {
  getSettingsByType,
  restoreSettingsConfig,
  updateSettingsConfig,
} from '../../../rest/settingConfigAPI';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import { getSettingPageEntityBreadCrumb } from '../../../utils/GlobalSettingsUtils';
import {
  boostModeOptions,
  getEffectiveRankingConfiguration,
  getEntitySearchConfig,
  getSearchSettingCategories,
  scoreModeOptions,
} from '../../../utils/SearchSettingsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import CollapseHeader from '../../common/CollapseHeader/CollapseHeader';
import TitleBreadcrumb from '../../common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../common/TitleBreadcrumb/TitleBreadcrumb.interface';
import FieldValueBoostDialog from '../../discovery/personal-space/Profile/tabs/platform-settings/search/FieldValueBoostDialog';
import PageLayoutV1 from '../../PageLayoutV1/PageLayoutV1';
import FieldConfiguration from '../FieldConfiguration/FieldConfiguration';
import FieldValueBoostList from '../FieldValueBoostList/FieldValueBoostList';
import SearchPreview from '../SearchPreview/SearchPreview';
import TermBoostList from '../TermBoostList/TermBoostList';

const EntitySearchSettings = () => {
  const { t } = useTranslation();
  const { fqn } = useRequiredParams<{
    fqn: keyof typeof ENTITY_PATH;
  }>();

  const { permissions } = usePermissionProvider();
  const { isAdminUser } = useAuth();
  const {
    setAppPreferences,
    appPreferences: { searchConfig, ...appPreferences },
  } = useApplicationStore();

  const [isSaving, setIsSaving] = useState(false);
  const [searchSettings, setSearchSettings] =
    useState<EntitySearchSettingsState>({
      searchFields: undefined,
      fieldValueBoosts: [],
      boostMode: BoostMode.Multiply,
      scoreMode: ScoreMode.Avg,
      highlightFields: [],
      termBoosts: [],
      isUpdated: false,
    });
  const [previewSearchConfig, setPreviewSearchConfig] =
    useState<SearchSettings>(searchConfig ?? {});
  const [showNewTermBoost, setShowNewTermBoost] = useState<boolean>(false);
  const [showNewFieldValueBoost, setShowNewFieldValueBoost] =
    useState<boolean>(false);
  const [selectedFieldValueBoost, setSelectedFieldValueBoost] = useState<
    FieldValueBoost | undefined
  >();
  const [allowedFields, setAllowedFields] = useState<AllowedSearchFields[]>([]);
  const [customProperties, setCustomProperties] = useState<AllowedFieldField[]>(
    []
  );
  const [activeKey, setActiveKey] = useState<string>('ranking');
  const [lastAddedSearchField, setLastAddedSearchField] = useState<
    string | null
  >(null);

  const entityType = useMemo(() => ENTITY_PATH[fqn], [fqn]);

  const getEntityConfiguration = useMemo(() => {
    return getEntitySearchConfig(searchConfig, entityType);
  }, [searchConfig, entityType]);

  const rankingConfiguration = useMemo(
    () =>
      getEffectiveRankingConfiguration(
        searchConfig,
        getEntityConfiguration ?? null
      ),
    [searchConfig, getEntityConfiguration]
  );

  const entityData = useMemo(() => {
    const settingCategories = getSearchSettingCategories(
      permissions,
      isAdminUser ?? false
    );

    return settingCategories?.find((data) => data.key.split('.')[2] === fqn);
  }, [permissions, isAdminUser, fqn]);

  const entitySearchFields = useMemo(() => {
    if (!searchSettings.searchFields) {
      return [];
    }

    return searchSettings.searchFields.map((field: FieldBoost) => ({
      fieldName: field.field,
      weight: field.boost ?? 0,
      matchType: field.matchType || MatchType.Standard,
    }));
  }, [searchSettings.searchFields]);

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () =>
      getSettingPageEntityBreadCrumb(
        GlobalSettingsMenuCategory.PREFERENCES,
        startCase(entityType),
        GlobalSettingOptions.SEARCH_SETTINGS
      ),
    []
  );

  const entityFields: AllowedFieldField[] = useMemo(() => {
    const currentEntityFields =
      allowedFields.find(
        (field: AllowedSearchFields) => field.entityType === entityType
      )?.fields ?? [];

    const regularFields = currentEntityFields.map(
      (field: AllowedFieldField) => ({
        name: field.name,
        description: field.description,
        // Server-derived: whether the index mapping can highlight this field. Dropping it here
        // would leave FieldConfiguration with undefined and disable every highlight toggle.
        highlight: field.highlight,
      })
    );

    return [...regularFields, ...customProperties];
  }, [allowedFields, entityType, customProperties]);

  const fieldValueBoostOptions = useMemo(() => {
    if (!isEmpty(searchConfig?.allowedFieldValueBoosts)) {
      return searchConfig?.allowedFieldValueBoosts?.[0].fields?.map(
        (field: AllowedFieldValueBoostField) => field.name
      );
    }

    return [];
  }, [searchConfig]);

  const handleFieldSelection = (fieldName: string) => {
    setActiveKey('1');
    setLastAddedSearchField(fieldName);

    setSearchSettings((prev) => {
      const isFieldSelected = prev.searchFields?.some(
        (field) => field.field === fieldName
      );

      if (isFieldSelected) {
        return {
          ...prev,
          searchFields: prev.searchFields?.filter(
            (field) => field.field !== fieldName
          ),
          isUpdated: true,
        };
      } else {
        return {
          ...prev,
          searchFields: [
            {
              field: fieldName,
              boost: 0,
            },
            ...(prev.searchFields ?? []),
          ],
          isUpdated: true,
        };
      }
    });
  };

  const menuItems = useMemo(() => {
    return entityFields
      .filter(
        (field: AllowedFieldField) =>
          !searchSettings.searchFields?.some(
            (searchField: FieldBoost) => searchField.field === field.name
          )
      )
      .map((field: AllowedFieldField) => ({
        key: field.name,
        label: field.name,
        onClick: () => handleFieldSelection(field.name),
      }));
  }, [entityFields, searchSettings.searchFields]);

  const fetchSearchConfig = async () => {
    try {
      if (searchConfig) {
        return;
      }
      const configValue = await getSettingsByType(SettingType.SearchSettings);
      setAppPreferences({
        ...appPreferences,
        searchConfig: configValue as SearchSettings,
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  // Handle save changes - makes API call with all changes
  const updateSearchConfig = async (updatedData: EntitySearchSettingsState) => {
    if (!searchConfig || !getEntityConfiguration) {
      return;
    }

    try {
      setIsSaving(true);
      const updatedConfig = {
        ...searchConfig,
        assetTypeConfigurations: searchConfig.assetTypeConfigurations?.map(
          (config: AssetTypeConfiguration) =>
            config.assetType === entityType
              ? { ...config, ...updatedData }
              : config
        ),
      };

      const configData = {
        config_type: SettingType.SearchSettings,
        config_value: updatedConfig,
      };

      const { data } = await updateSettingsConfig(configData as Settings);
      const updatedSearchConfig = data.config_value as SearchSettings;

      // Update app preferences
      setAppPreferences({
        ...appPreferences,
        searchConfig: updatedSearchConfig,
      });

      showSuccessToast(
        t('server.update-entity-success', {
          entity: t('label.search-setting-plural'),
        })
      );

      const savedEntityConfig =
        updatedSearchConfig.assetTypeConfigurations?.find(
          (config: AssetTypeConfiguration) => config.assetType === entityType
        );

      setSearchSettings((prev) => ({
        ...prev,
        ...savedEntityConfig,
        isUpdated: false,
      }));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  // Use the common function for different updates
  const handleSaveChanges = () => {
    if (!getEntityConfiguration) {
      return;
    }

    const updates = {
      searchFields: searchSettings.searchFields,
      highlightFields: searchSettings.highlightFields,
      termBoosts: searchSettings.termBoosts,
      fieldValueBoosts: searchSettings.fieldValueBoosts,
      scoreMode: searchSettings.scoreMode,
      boostMode: searchSettings.boostMode,
      ranking: searchSettings.ranking,
    };

    updateSearchConfig(updates);
  };

  const handleModeUpdate = (
    mode: 'boostMode' | 'scoreMode',
    value: BoostMode | ScoreMode
  ) => {
    if (mode === 'boostMode') {
      setSearchSettings((prev) => ({
        ...prev,
        boostMode: value as BoostMode,
        isUpdated: true,
      }));
    } else {
      setSearchSettings((prev) => ({
        ...prev,
        scoreMode: value as ScoreMode,
        isUpdated: true,
      }));
    }
  };

  const updateRankingSettings = (
    update: (ranking: RankingConfiguration) => RankingConfiguration
  ) => {
    setSearchSettings((prev) => ({
      ...prev,
      ranking: update(prev.ranking ?? {}),
      isUpdated: true,
    }));
  };

  const handleRankingEnabledChange = (enabled: boolean) => {
    updateRankingSettings((ranking) => ({
      ...ranking,
      enabled,
    }));
  };

  const handleRankingStageWeightChange = (
    stageIndex: number,
    weight: number | null
  ) => {
    updateRankingSettings((ranking) => ({
      ...ranking,
      stages: (ranking.stages ?? []).map((stage, index) => {
        if (index !== stageIndex) {
          return stage;
        }

        return weight === null ? omit(stage, 'weight') : { ...stage, weight };
      }),
    }));
  };

  const handleRankingSignalBoostModeChange = (boostMode: BoostMode) => {
    updateRankingSettings((ranking) => ({
      ...ranking,
      signals: {
        ...(ranking.signals ?? {}),
        boostMode,
      },
    }));
  };

  const handleRankingSignalScoreModeChange = (scoreMode: ScoreMode) => {
    updateRankingSettings((ranking) => ({
      ...ranking,
      signals: {
        ...(ranking.signals ?? {}),
        scoreMode,
      },
    }));
  };

  const handleRankingSignalMaxBoostChange = (maxBoost: number | null) => {
    updateRankingSettings((ranking) => ({
      ...ranking,
      signals:
        maxBoost === null
          ? omit(ranking.signals ?? {}, 'maxBoost')
          : {
              ...(ranking.signals ?? {}),
              maxBoost,
            },
    }));
  };

  const handleFieldWeightChange = (fieldName: string, value: number) => {
    setSearchSettings((prev) => {
      const updatedFields = prev.searchFields?.map((field: FieldBoost) =>
        field.field === fieldName ? { ...field, boost: value } : field
      );

      return {
        ...prev,
        searchFields: updatedFields,
        isUpdated: true,
      };
    });
  };

  const handleMatchTypeChange = (fieldName: string, matchType: MatchType) => {
    setSearchSettings((prev) => {
      const updatedFields = prev.searchFields?.map((field: FieldBoost) =>
        field.field === fieldName ? { ...field, matchType } : field
      );

      return {
        ...prev,
        searchFields: updatedFields,
        isUpdated: true,
      };
    });
  };

  const handleHighlightFieldsChange = (fieldName: string) => {
    const updatedHighlightFields = searchSettings.highlightFields?.includes(
      fieldName
    )
      ? searchSettings.highlightFields?.filter(
          (highlightField) => highlightField !== fieldName
        )
      : [...(searchSettings.highlightFields ?? []), fieldName];

    setSearchSettings((prev) => ({
      ...prev,
      highlightFields: updatedHighlightFields,
      isUpdated: true,
    }));
  };

  const handleDeleteSearchField = (fieldName: string) => {
    setSearchSettings((prev) => ({
      ...prev,
      searchFields: (prev.searchFields ?? []).filter(
        (field) => field.field !== fieldName
      ),
      isUpdated: true,
    }));
  };

  // Term Boost

  const handleAddNewTermBoost = () => {
    setShowNewTermBoost(true);
    setActiveKey('2');
  };

  const handleTermBoostChange = (newTermBoost: TermBoost) => {
    if (!newTermBoost.value || !newTermBoost.boost) {
      return;
    }

    setSearchSettings((prev) => {
      const termBoosts = [...(prev.termBoosts || [])];
      const existingIndex = termBoosts.findIndex(
        (tb) => tb.value === newTermBoost.value
      );

      if (existingIndex >= 0) {
        termBoosts[existingIndex] = newTermBoost;
      } else {
        termBoosts.push(newTermBoost);
      }

      return {
        ...prev,
        termBoosts,
        isUpdated: true,
      };
    });

    setShowNewTermBoost(false);
  };

  const handleDeleteTermBoost = (value: string) => {
    if (!value) {
      setShowNewTermBoost(false);

      return;
    }

    setSearchSettings((prev) => ({
      ...prev,
      termBoosts: prev.termBoosts?.filter((tb) => tb.value !== value) || [],
      isUpdated: true,
    }));
  };

  // Field Value Boost

  const handleAddNewFieldValueBoost = () => {
    setSelectedFieldValueBoost(undefined);
    setShowNewFieldValueBoost(true);
    setActiveKey('3');
  };

  const handleEditFieldValueBoost = (boost: FieldValueBoost) => {
    setSelectedFieldValueBoost(boost);
    setShowNewFieldValueBoost(true);
  };

  const handleSaveFieldValueBoost = async (values: FieldValueBoost) => {
    const fieldValueBoosts = [...(searchSettings.fieldValueBoosts || [])];
    const existingIndex = fieldValueBoosts.findIndex(
      (boost) => boost.field === values.field
    );

    if (existingIndex >= 0) {
      fieldValueBoosts[existingIndex] = values;
    } else {
      fieldValueBoosts.push(values);
    }

    setSearchSettings((prev) => ({
      ...prev,
      fieldValueBoosts,
      isUpdated: true,
    }));

    setShowNewFieldValueBoost(false);
    setSelectedFieldValueBoost(undefined);
  };

  const handleDeleteFieldValueBoost = (fieldName: string) => {
    setSearchSettings((prev) => ({
      ...prev,
      fieldValueBoosts:
        prev.fieldValueBoosts?.filter((fb) => fb.field !== fieldName) || [],
      isUpdated: true,
    }));
  };

  const handleRestoreDefaults = async () => {
    try {
      const { data } = await restoreSettingsConfig(SettingType.SearchSettings);

      const updatedSearchConfig = data as SearchSettings;

      const updatedAssetSearchSettings =
        updatedSearchConfig.assetTypeConfigurations?.find(
          (config) => config.assetType === entityType
        );

      setAppPreferences({
        ...appPreferences,
        searchConfig: updatedSearchConfig,
      });

      setSearchSettings({
        ...updatedAssetSearchSettings,
        isUpdated: false,
      });

      showSuccessToast(
        t('server.restore-entity-success', {
          entity: t('label.search-setting-plural'),
        })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleCollapseChange = (key: string | string[]) => {
    setActiveKey(Array.isArray(key) ? key[0] : key);
  };

  const fetchCustomProperties = async () => {
    try {
      const properties = await getCustomPropertiesByEntityType(entityType);

      const formattedProperties: AllowedFieldField[] = properties.map(
        (prop: CustomProperty) => ({
          name: `extension.${prop.name}`,
          description: `${
            prop.description ?? prop.displayName
          } (Custom Property)`,
        })
      );

      setCustomProperties(formattedProperties);
    } catch (error) {
      setCustomProperties([]);
    }
  };

  useEffect(() => {
    fetchSearchConfig();
  }, []);

  useEffect(() => {
    if (searchConfig) {
      setAllowedFields(searchConfig?.allowedFields ?? []);
    }
  }, [searchConfig]);

  useEffect(() => {
    if (entityType) {
      fetchCustomProperties();
    }
  }, [entityType]);

  useEffect(() => {
    if (getEntityConfiguration) {
      setSearchSettings({
        searchFields: getEntityConfiguration?.searchFields,
        boostMode: getEntityConfiguration?.boostMode,
        scoreMode: getEntityConfiguration?.scoreMode,
        highlightFields: getEntityConfiguration?.highlightFields,
        fieldValueBoosts: getEntityConfiguration?.fieldValueBoosts,
        termBoosts: getEntityConfiguration?.termBoosts,
        ranking: rankingConfiguration,
        isUpdated: false,
      });
    }
  }, [getEntityConfiguration, rankingConfiguration]);

  // Update preview config whenever searchSettings change
  useEffect(() => {
    if (!searchConfig || !entityType) {
      return;
    }

    // Create updated config for preview
    const updatedConfig: SearchSettings = {
      ...searchConfig,
      assetTypeConfigurations: searchConfig.assetTypeConfigurations?.map(
        (config: AssetTypeConfiguration) =>
          config.assetType === entityType
            ? {
                ...config,
                searchFields: searchSettings.searchFields,
                highlightFields: searchSettings.highlightFields,
                termBoosts: searchSettings.termBoosts,
                fieldValueBoosts: searchSettings.fieldValueBoosts,
                scoreMode: searchSettings.scoreMode,
                boostMode: searchSettings.boostMode,
                ranking: searchSettings.ranking,
              }
            : config
      ),
    };

    if (searchSettings.searchFields !== undefined) {
      setPreviewSearchConfig((prev) =>
        JSON.stringify(prev) !== JSON.stringify(updatedConfig)
          ? updatedConfig
          : prev
      );
    }
  }, [searchSettings, searchConfig, entityType]);

  const renderRankingFields = (fields: string[] = []) => (
    <div className="ranking-field-list tw:mt-1 tw:flex tw:flex-wrap tw:gap-1.5">
      {fields.map((field) => (
        // The tooltip trigger is capped too, or its max-content width lets a
        // long field name overflow the card instead of truncating.
        <Tooltip key={field} title={field} triggerClassName="tw:max-w-full">
          <Badge
            className="tw:block tw:max-w-full tw:truncate"
            color="gray"
            size="md"
            type="color">
            {field}
          </Badge>
        </Tooltip>
      ))}
    </div>
  );

  const renderRankingStage = (stage: RankingStage, stageIndex: number) => {
    const stageName = stage.name ?? '';
    const stageKey = `${stageName || 'unnamed'}-${stageIndex}`;
    const stageTestId = stageName
      ? `ranking-stage-${stageName}`
      : `ranking-stage-unnamed-${stageIndex}`;
    const minimumShouldMatchSuffix = stage.minimumShouldMatch
      ? ` (${stage.minimumShouldMatch})`
      : '';
    const matchType = stage.matchType
      ? `${startCase(stage.matchType)}${minimumShouldMatchSuffix}`
      : t('label.no-data');

    return (
      <div
        className="ranking-settings-card tw:rounded-xl tw:border tw:border-secondary tw:bg-surface tw:px-5 tw:py-4"
        data-testid={stageTestId}
        key={stageKey}>
        <Box
          align="center"
          className="layout-row m-b-xs"
          style={getLayoutGutter(12, 12)}
          wrap="wrap">
          <Box className="layout-column tw:block" style={{ flex: 'auto' }}>
            <Typography
              className="ranking-stage-title tw:text-primary"
              size="text-md"
              weight="medium">
              {stageName ? startCase(stageName) : t('label.no-data')}
            </Typography>
          </Box>
          <Box className="layout-column ranking-number-control tw:flex tw:flex-col tw:gap-1.5">
            <Typography className="text-xs font-normal" color="secondary">
              {t('label.weight')}
            </Typography>
            <NumberInput
              aria-label={t('label.value')}
              minValue={1}
              value={stage.weight ?? Number.NaN}
              onChange={(value) =>
                handleRankingStageWeightChange(
                  stageIndex,
                  Number.isNaN(value) ? null : value
                )
              }
            />
          </Box>
        </Box>
        {stage.purpose && (
          <Typography
            as="p"
            className="ranking-stage-purpose tw:mt-2 tw:mb-3.5 tw:leading-5.5"
            color="secondary"
            size="text-sm">
            {stage.purpose}
          </Typography>
        )}
        <Grid
          className="layout-row layout-grid ranking-stage-meta tw:mb-0"
          style={getLayoutGutter(12, 12)}>
          <Grid.Item className="layout-column" span={12}>
            <Typography className="text-xs font-normal" color="secondary">
              {t('label.match-type')}
            </Typography>
            <Typography
              as="p"
              className="ranking-stage-value tw:m-0 tw:leading-5.5 tw:text-primary"
              size="text-sm">
              {matchType}
            </Typography>
          </Grid.Item>
          <Grid.Item className="layout-column" span={24}>
            <Typography className="text-xs font-normal" color="secondary">
              {t('label.field-plural')}
            </Typography>
            {renderRankingFields(stage.fields)}
          </Grid.Item>
        </Grid>
      </div>
    );
  };

  const renderRankingSettings = () => {
    const ranking = searchSettings.ranking;

    if (!ranking) {
      return (
        <Typography color="secondary">
          {t('message.no-data-available')}
        </Typography>
      );
    }

    const signals = ranking.signals;

    return (
      <div
        className="ranking-configuration tw:flex tw:flex-col tw:gap-3"
        data-testid="ranking-settings">
        <div className="ranking-settings-card tw:rounded-xl tw:border tw:border-secondary tw:bg-surface tw:px-5 tw:py-4">
          <Grid
            className="layout-row layout-grid tw:items-center"
            style={getLayoutGutter(12, 12)}>
            <Grid.Item className="layout-column" span={16}>
              <Typography className="text-xs font-normal" color="secondary">
                {t('label.algorithm')}
              </Typography>
              <Typography as="p" className="m-0">
                {ranking.algorithm
                  ? startCase(ranking.algorithm)
                  : t('label.no-data')}
              </Typography>
            </Grid.Item>
            <Grid.Item
              className="layout-column ranking-enabled-control tw:flex tw:flex-col tw:items-end tw:gap-1.5"
              span={8}>
              <Typography className="text-xs font-normal" color="secondary">
                {t('label.enabled')}
              </Typography>
              <Toggle
                data-testid="ranking-enabled-switch"
                isSelected={ranking.enabled ?? false}
                size="sm"
                onChange={handleRankingEnabledChange}
              />
            </Grid.Item>
          </Grid>
        </div>

        {(ranking.stages ?? []).map(renderRankingStage)}

        {signals && (
          <div
            className="ranking-settings-card tw:rounded-xl tw:border tw:border-secondary tw:bg-surface tw:px-5 tw:py-4"
            data-testid="ranking-signals">
            {signals.purpose && (
              <Typography as="p" className="m-b-xs" color="secondary">
                {signals.purpose}
              </Typography>
            )}
            <Typography as="p" className="m-b-sm" color="secondary">
              {t('message.search-ranking-signals-explanation')}
            </Typography>
            <Grid
              className="layout-row layout-grid"
              style={getLayoutGutter(12, 12)}>
              <Grid.Item className="layout-column" span={12}>
                <Typography className="text-xs font-normal" color="secondary">
                  {t('label.boost-mode')}
                </Typography>
                <Select
                  aria-label={t('label.boost-mode')}
                  items={boostModeOptions}
                  value={signals.boostMode ?? null}
                  onChange={(key) =>
                    handleRankingSignalBoostModeChange(key as BoostMode)
                  }>
                  {(item) => <Select.Item id={item.id} label={item.label} />}
                </Select>
              </Grid.Item>
              <Grid.Item className="layout-column" span={12}>
                <Typography className="text-xs font-normal" color="secondary">
                  {t('label.score-mode')}
                </Typography>
                <Select
                  aria-label={t('label.score-mode')}
                  items={scoreModeOptions}
                  value={signals.scoreMode ?? null}
                  onChange={(key) =>
                    handleRankingSignalScoreModeChange(key as ScoreMode)
                  }>
                  {(item) => <Select.Item id={item.id} label={item.label} />}
                </Select>
              </Grid.Item>
              <Grid.Item
                className="layout-column ranking-number-control tw:flex tw:flex-col tw:gap-1.5"
                span={12}>
                <Typography className="text-xs font-normal" color="secondary">
                  {t('label.max')}
                </Typography>
                <NumberInput
                  aria-label={t('label.value')}
                  minValue={0.1}
                  step={0.1}
                  value={signals.maxBoost ?? Number.NaN}
                  onChange={(value) =>
                    handleRankingSignalMaxBoostChange(
                      Number.isNaN(value) ? null : value
                    )
                  }
                />
              </Grid.Item>
              <Grid.Item className="layout-column" span={24}>
                <Typography className="text-xs font-normal" color="secondary">
                  {t('label.field-plural')}
                </Typography>
                {renderRankingFields(signals.fields)}
              </Grid.Item>
            </Grid>
          </div>
        )}
      </div>
    );
  };

  const EntityIcon = entityData?.icon;

  return (
    <PageLayoutV1
      className="entity-search-settings tw:bg-utility-gray-blue-50"
      mainContainerClassName="p-t-0"
      pageTitle={t('label.search')}>
      <Grid
        className="layout-row layout-grid entity-search-settings-header bg-white m-b-lg p-box m-0 tw:rounded-xl tw:border tw:border-secondary"
        data-testid="entity-search-settings-header"
        style={getLayoutGutter(0, 16)}>
        <Grid.Item className="layout-column" span={24}>
          <TitleBreadcrumb titleLinks={breadcrumbs} />
        </Grid.Item>
        <Grid.Item className="layout-column flex items-center gap-4" span={24}>
          {EntityIcon && (
            <EntityIcon className="entity-icon tw:size-[55px] tw:shrink-0" />
          )}
          <div
            className="page-header-container"
            data-testid="page-header-container">
            <Typography
              as="h5"
              className="heading"
              data-testid="heading"
              size="text-md"
              weight="semibold">
              {entityData?.label}
            </Typography>
            <Typography
              as="p"
              className="sub-heading"
              data-testid="sub-heading">
              {entityData?.description}
            </Typography>
          </div>
        </Grid.Item>
      </Grid>
      <Box
        className="layout-row d-flex gap-5 items-start entity-search-settings-content m-x-0 tw:my-5 tw:h-[calc(100vh-250px)] tw:overflow-hidden"
        wrap="wrap">
        <Box
          className="layout-column d-flex flex-column settings-left-panel no-scrollbar tw:h-full tw:overflow-y-auto"
          style={{
            maxWidth: '33.33333333333333%',
            flex: '0 0 33.33333333333333%',
          }}>
          <Accordion
            className="w-full entity-collapse-container"
            expandedKeys={new Set([activeKey].filter(Boolean))}
            onExpandedChange={(keys) =>
              handleCollapseChange([...keys].map(String))
            }>
            <AccordionItem id="ranking" key="ranking">
              <AccordionHeader className="tw:flex-row-reverse">
                <Typography className="text-md font-semibold">
                  {t('label.ranking-detail-plural')}
                </Typography>
              </AccordionHeader>
              <AccordionPanel>
                <div className="bg-white border-radius-card configuration-container ranking-configuration-container tw:max-h-[45vh] tw:w-full tw:overflow-y-auto tw:p-0">
                  {renderRankingSettings()}
                </div>
              </AccordionPanel>
            </AccordionItem>
            <AccordionItem id="1" key="1">
              <CollapseHeader
                dataTestId="add-field-btn"
                menuItems={menuItems}
                title={
                  <AccordionHeader>
                    {t('label.matching-fields')}
                  </AccordionHeader>
                }
              />
              <AccordionPanel>
                <div className="bg-white configuration-container tw:max-h-[45vh] tw:w-full tw:overflow-y-auto tw:p-0">
                  <Box
                    className="layout-row p-y-xs"
                    data-testid="field-configurations"
                    wrap="wrap">
                    {entitySearchFields.map(
                      (
                        field: {
                          fieldName: string;
                          weight: number;
                          matchType?: MatchType;
                        },
                        index: number
                      ) => (
                        <Box
                          className="layout-column tw:block m-b-sm"
                          key={field.fieldName}
                          style={{ maxWidth: '100%', flex: '0 0 100%' }}>
                          <FieldConfiguration
                            entityFields={entityFields}
                            field={field}
                            index={index}
                            initialOpen={
                              field.fieldName === lastAddedSearchField
                            }
                            key={field.fieldName}
                            searchSettings={searchSettings}
                            onDeleteSearchField={handleDeleteSearchField}
                            onFieldWeightChange={handleFieldWeightChange}
                            onHighlightFieldsChange={
                              handleHighlightFieldsChange
                            }
                            onMatchTypeChange={handleMatchTypeChange}
                          />
                        </Box>
                      )
                    )}
                    {/* Score Mode and Boost Mode Section */}
                    <Box className="layout-column flex flex-col w-full">
                      <div className="p-y-xs p-x-sm border-radius-card m-b-sm bg-white config-section-content tw:border tw:border-secondary">
                        <Typography
                          className="text-xs font-normal"
                          color="secondary">
                          {t('label.score-mode')}
                        </Typography>
                        <Select
                          aria-label={t('label.score-mode')}
                          data-testid="score-mode-select"
                          items={scoreModeOptions}
                          value={searchSettings.scoreMode ?? null}
                          onChange={(key) =>
                            handleModeUpdate('scoreMode', key as ScoreMode)
                          }>
                          {(item) => (
                            <Select.Item id={item.id} label={item.label} />
                          )}
                        </Select>
                      </div>
                      <div className="p-y-xs p-x-sm border-radius-card m-b-sm bg-white config-section-content tw:border tw:border-secondary">
                        <Typography
                          className="text-xs font-normal"
                          color="secondary">
                          {t('label.boost-mode')}
                        </Typography>
                        <Select
                          aria-label={t('label.boost-mode')}
                          data-testid="boost-mode-select"
                          items={boostModeOptions}
                          value={searchSettings.boostMode ?? null}
                          onChange={(key) =>
                            handleModeUpdate('boostMode', key as BoostMode)
                          }>
                          {(item) => (
                            <Select.Item id={item.id} label={item.label} />
                          )}
                        </Select>
                      </div>
                    </Box>
                  </Box>
                </div>
              </AccordionPanel>
            </AccordionItem>
            <AccordionItem id="2" key="2">
              <CollapseHeader
                dataTestId="add-term-boost-btn"
                handleAddNewBoost={handleAddNewTermBoost}
                title={
                  <AccordionHeader>{t('label.term-boost')}</AccordionHeader>
                }
              />
              <AccordionPanel>
                <div className="bg-white border-radius-card configuration-container tw:max-h-[45vh] tw:w-full tw:overflow-y-auto tw:p-0">
                  <TermBoostList
                    className="flex-column justify-center"
                    handleDeleteTermBoost={handleDeleteTermBoost}
                    handleTermBoostChange={handleTermBoostChange}
                    showNewTermBoost={showNewTermBoost}
                    termBoosts={searchSettings.termBoosts ?? []}
                  />
                </div>
              </AccordionPanel>
            </AccordionItem>
            <AccordionItem id="3" key="3">
              <CollapseHeader
                dataTestId="add-field-value-boost-btn"
                handleAddNewBoost={handleAddNewFieldValueBoost}
                title={
                  <AccordionHeader>
                    {t('label.field-value-boost')}
                  </AccordionHeader>
                }
              />
              <AccordionPanel>
                <div className="bg-white border-radius-card configuration-container tw:max-h-[45vh] tw:w-full tw:overflow-y-auto tw:p-0">
                  <FieldValueBoostList
                    entitySearchSettingsPage
                    dataTestId="entity-field-value-boost-table"
                    fieldValueBoosts={searchSettings.fieldValueBoosts ?? []}
                    handleDeleteFieldValueBoost={handleDeleteFieldValueBoost}
                    handleEditFieldValueBoost={handleEditFieldValueBoost}
                    isLoading={false}
                  />
                </div>
              </AccordionPanel>
            </AccordionItem>
          </Accordion>
        </Box>
        <Box
          className="layout-column bg-white border-radius-card p-box h-full d-flex flex-column preview-section tw:flex-2 tw:border tw:border-secondary"
          style={{ maxWidth: '66.66666666666666%' }}>
          <SearchPreview
            disabledSave={!searchSettings.isUpdated || isSaving}
            handleRestoreDefaults={handleRestoreDefaults}
            handleSaveChanges={handleSaveChanges}
            isSaving={isSaving}
            searchConfig={previewSearchConfig}
          />
        </Box>
      </Box>

      {showNewFieldValueBoost && (
        <FieldValueBoostDialog
          boost={selectedFieldValueBoost}
          fieldOptions={fieldValueBoostOptions ?? []}
          onClose={() => {
            setShowNewFieldValueBoost(false);
            setSelectedFieldValueBoost(undefined);
          }}
          onSave={handleSaveFieldValueBoost}
        />
      )}
    </PageLayoutV1>
  );
};

export default EntitySearchSettings;
