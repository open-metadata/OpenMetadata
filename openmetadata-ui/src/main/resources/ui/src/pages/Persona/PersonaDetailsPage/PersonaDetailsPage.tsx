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
  Button,
  FeaturedIcon,
  Grid,
  SimpleModal,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Persona as PersonaIcon,
  SuccessfulTests,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isUndefined } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import Description from '../../../components/common/EntityDescription/Description';
import ManageButton from '../../../components/common/EntityPageInfos/ManageButton/ManageButton';
import { ManageMenuItem as ItemType } from '../../../components/common/EntityPageInfos/ManageButton/ManageMenu';
import Loader from '../../../components/common/Loader/Loader';
import { ManageButtonItemLabel } from '../../../components/common/ManageButtonContentItem/ManageButtonContentItem.component';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { UserSelectableList } from '../../../components/common/UserSelectableList/UserSelectableList.component';
import { isPrebuiltPersona } from '../../../components/discovery/personal-space/Profile/tabs/personas/prebuiltPersona.utils';
import EntityHeaderTitle from '../../../components/Entity/EntityHeaderTitle/EntityHeaderTitle.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import { CustomizeUI } from '../../../components/Settings/Persona/CustomizeUI/CustomizeUI';
import { UsersTab } from '../../../components/Settings/Users/UsersTab/UsersTabs.component';
import { GlobalSettingsMenuCategory } from '../../../constants/GlobalSettings.constants';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Persona } from '../../../generated/entity/teams/persona';
import { Include } from '../../../generated/type/include';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { getPersonaByName, updatePersona } from '../../../rest/PersonaAPI';
import { getUserById } from '../../../rest/userAPI';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getCustomizePageCategories } from '../../../utils/Persona/PersonaUtils';
import {
  getPersonaDetailsPath,
  getSettingPath,
} from '../../../utils/RouterUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';

const CUSTOMIZE_UI_KEY = 'customize-ui';

export const PersonaDetailsPage = () => {
  const { fqn } = useFqn();
  const navigate = useNavigate();
  const { currentUser, setCurrentUser } = useApplicationStore();
  const [personaDetails, setPersonaDetails] = useState<Persona>();
  const [isLoading, setIsLoading] = useState(true);
  const [isConfirmModalVisible, setIsConfirmModalVisible] = useState(false);
  const [isConfirmModalLoading, setIsConfirmModalLoading] = useState(false);
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { activeKey, activeCategory, fullHash } = useMemo(() => {
    const activeKey = (
      location.hash?.replace('#', '') || CUSTOMIZE_UI_KEY
    ).split('.')[0];
    const activeCategory = (location.hash?.replace('#', '') || '').split(
      '.'
    )[1];

    return {
      activeKey,
      activeCategory,
      fullHash: location.hash?.replace('#', ''),
    };
  }, [location.hash]);

  // Personas aren't soft-deletable through this page (ManageButton is passed a hardcoded
  // `deleted={false}` below), so this call is deliberately ungated — no `deleted` option.
  // canEditDescription is also an explicit-deny-wins fix, same precedent as canViewBasic
  // (Task 6 Finding 1): a field-specific deny now wins over a broader EditAll grant.
  const {
    canEditAll,
    canEditDescription,
    canDelete: hasDeletePermission,
    error: permissionsError,
  } = useEntityPermissions(ResourceEntity.PERSONA, fqn);

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(permissionsError as AxiosError);
    }
  }, [permissionsError]);

  // A prebuilt persona keeps the name and description it ships with.
  const isPrebuilt = isPrebuiltPersona(personaDetails);
  const canEditDetails = canEditDescription && !isPrebuilt;

  const breadcrumb = useMemo(() => {
    const breadcrumbList = [
      {
        name: t('label.persona-plural'),
        url: getSettingPath(GlobalSettingsMenuCategory.PERSONA),
      },
      {
        name: getEntityName(personaDetails),
        url: `${getPersonaDetailsPath(fqn)}#customize-ui`,
      },
    ];

    if (activeCategory) {
      const category = getCustomizePageCategories().find(
        (category) => category.key === activeCategory
      );

      if (category) {
        breadcrumbList.push({
          name: category.label ?? '',
          url: '',
        });
      }
    }

    return breadcrumbList;
  }, [personaDetails, activeCategory, fqn]);

  const fetchPersonaDetails = async () => {
    try {
      setIsLoading(true);
      const persona = await getPersonaByName(fqn);
      setPersonaDetails(persona);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  useEffect(() => {
    if (fqn) {
      fetchPersonaDetails();
    }
  }, [fqn]);

  //   Add #customize-ui to URL if # doesn't exist
  useEffect(() => {
    if (location.hash) {
      return;
    }

    if (!location.hash.includes(CUSTOMIZE_UI_KEY)) {
      navigate(
        {
          pathname: location.pathname,
          search: location.search,
          hash: '#customize-ui',
        },
        { replace: true }
      );
    }
  }, []);

  const fetchCurrentUser = useCallback(async () => {
    try {
      if (currentUser) {
        const user = await getUserById(currentUser.id, {
          fields: [TabSpecificField.PERSONAS, TabSpecificField.DEFAULT_PERSONA],
          include: Include.All,
        });

        setCurrentUser({
          ...currentUser,
          ...user,
          defaultPersona: user.defaultPersona,
        });
      }
    } catch {
      return;
    }
  }, [currentUser, setCurrentUser]);

  const handlePersonaUpdate = useCallback(
    async (data: Partial<Persona>, shouldRefetch = false) => {
      if (!personaDetails) {
        return false;
      }
      const diff = compare(personaDetails, { ...personaDetails, ...data });

      try {
        const response = await updatePersona(personaDetails?.id, diff);
        setPersonaDetails(response);
        if (shouldRefetch) {
          await fetchCurrentUser();
        }

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      }
    },
    [fetchCurrentUser, personaDetails]
  );

  const handleRemoveUser = useCallback(
    (userId: string) => {
      const updatedUsers = personaDetails?.users?.filter(
        (user) => user.id !== userId
      );

      handlePersonaUpdate({ users: updatedUsers }, true);
    },
    [handlePersonaUpdate, personaDetails]
  );

  const handleAfterDeleteAction = async () => {
    await fetchCurrentUser();
    navigate(getSettingPath(GlobalSettingsMenuCategory.PERSONA));
  };

  const handleDefaultActionClick = useCallback(() => {
    setIsConfirmModalVisible(true);
  }, []);

  const handleConfirmDefaultAction = useCallback(async () => {
    if (!personaDetails) {
      return;
    }

    try {
      setIsConfirmModalLoading(true);
      const isCurrentlyDefault = personaDetails.default;
      const updatedPersona = {
        ...personaDetails,
        default: !isCurrentlyDefault,
      };
      const jsonPatch = compare(personaDetails, updatedPersona);

      const response = await updatePersona(personaDetails.id, jsonPatch);

      const successMessage = isCurrentlyDefault
        ? t('message.default-persona-removed-successfully')
        : t('message.default-persona-set-successfully');

      setPersonaDetails(response);
      showSuccessToast(successMessage);
      setIsConfirmModalVisible(false);

      // Fetch updated user data (backend automatically updates user's defaultPersona)
      await fetchCurrentUser();
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.default-persona-update-error')
      );
    } finally {
      setIsConfirmModalLoading(false);
    }
  }, [personaDetails, fetchCurrentUser, t]);

  const handleCancelSetAsDefault = useCallback(() => {
    setIsConfirmModalVisible(false);
  }, []);

  const handleTabClick = useCallback(
    (key: string) => {
      if (fullHash === key) {
        return;
      }

      navigate({
        hash: key,
      });
    },
    [navigate, fullHash]
  );

  const tabItems = useMemo(() => {
    return [
      {
        label: t('label.customize-ui'),
        key: CUSTOMIZE_UI_KEY,
        children: <CustomizeUI />,
      },
      {
        label: t('label.user-plural'),
        key: 'users',
        children: (
          <UsersTab
            users={personaDetails?.users ?? []}
            onRemoveUser={handleRemoveUser}
          />
        ),
      },
    ];
  }, [canEditAll, personaDetails, t]);

  const activeTabContent = useMemo(
    () => tabItems.find((item) => item.key === activeKey)?.children,
    [activeKey, tabItems]
  );

  const extraDropdownContent = useMemo(() => {
    const isDefault = personaDetails?.default;

    return [
      {
        key: isDefault ? 'remove-default' : 'set-as-default',
        label: (
          <ManageButtonItemLabel
            description={
              isDefault
                ? t('message.remove-default-persona-description')
                : t('message.set-default-persona-menu-description')
            }
            icon={isDefault ? XCircle : SuccessfulTests}
            id={isDefault ? 'remove-default-button' : 'set-as-default-button'}
            name={
              isDefault ? t('label.remove-default') : t('label.set-as-default')
            }
          />
        ),
        onClick: handleDefaultActionClick,
      },
    ] as ItemType[];
  }, [personaDetails?.default, handleDefaultActionClick]);

  if (isLoading) {
    return <Loader />;
  }

  if (isUndefined(personaDetails)) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder data-testid="no-data-placeholder" />
      </div>
    );
  }

  return (
    <PageLayoutV1 pageTitle={personaDetails.name}>
      <Grid
        className="layout-row layout-grid m-b-md tw:isolate"
        style={getLayoutGutter(0, 16)}>
        <Grid.Item className="layout-column" span={24}>
          <div className="d-flex justify-between items-start">
            <div className="tw:w-19/20">
              <TitleBreadcrumb titleLinks={breadcrumb} />
              <EntityHeaderTitle
                className="m-t-xs"
                displayName={personaDetails.displayName}
                icon={
                  <FeaturedIcon color="brand" icon={PersonaIcon} size="lg" />
                }
                name={personaDetails?.name}
                serviceName={personaDetails.name}
              />
            </div>
            <ManageButton
              afterDeleteAction={handleAfterDeleteAction}
              allowSoftDelete={false}
              canDelete={!isPrebuilt && (canEditAll || hasDeletePermission)}
              deleted={false}
              displayName={getEntityName(personaDetails)}
              editDisplayNamePermission={canEditDetails}
              entityFQN={personaDetails.fullyQualifiedName}
              entityId={personaDetails.id}
              entityName={personaDetails.name}
              entityType={EntityType.PERSONA}
              extraDropdownContent={extraDropdownContent}
              onEditDisplayName={async (data) => {
                await handlePersonaUpdate(data, true);
              }}
            />
          </div>
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Description
            description={personaDetails.description}
            entityName={personaDetails.name}
            entityType={EntityType.PERSONA}
            hasEditAccess={canEditDetails}
            showCommentsIcon={false}
            onDescriptionUpdate={async (description) => {
              await handlePersonaUpdate({ description });
            }}
          />
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Tabs
            selectedKey={activeKey}
            onSelectionChange={(key) => handleTabClick(String(key))}>
            <div className="tw:relative tw:mb-6 tw:border-b tw:border-secondary">
              <Tabs.List
                className="tw:w-full tw:items-center tw:gap-7"
                type="underline">
                {tabItems.map(({ key, label }) => (
                  <Tabs.Item id={key} key={key} label={label} />
                ))}
              </Tabs.List>
              {activeKey === 'users' && (
                <div className="tw:absolute tw:right-0 tw:bottom-2">
                  <UserSelectableList
                    hasPermission
                    multiSelect
                    selectedUsers={personaDetails.users ?? []}
                    onUpdate={async (users) => {
                      await handlePersonaUpdate({ users }, true);
                    }}>
                    <Button
                      color="primary"
                      data-testid="add-persona-button"
                      size="xs">
                      {t('label.add-entity', { entity: t('label.user') })}
                    </Button>
                  </UserSelectableList>
                </div>
              )}
            </div>
          </Tabs>
          <div>{activeTabContent}</div>
        </Grid.Item>
      </Grid>

      {/* Set Default Persona Confirmation Modal */}
      <SimpleModal
        data-testid="default-persona-confirmation-modal"
        isOkLoading={isConfirmModalLoading}
        isOpen={isConfirmModalVisible}
        okText={t('label.yes')}
        title={
          personaDetails?.default
            ? t('label.remove-default')
            : t('label.set-as-default')
        }
        onCancel={handleCancelSetAsDefault}
        onOk={handleConfirmDefaultAction}>
        <Typography>
          {personaDetails?.default
            ? t('message.remove-default-persona-confirmation', {
                persona: getEntityName(personaDetails),
              })
            : t('message.set-default-persona-confirmation', {
                persona: getEntityName(personaDetails),
              })}
        </Typography>
      </SimpleModal>
    </PageLayoutV1>
  );
};
