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
  ButtonUtility,
  Divider,
  FormField,
  HookForm,
  Input,
  Owner,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Check,
  Edit01,
  InfoCircle,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isEmpty, last } from 'lodash';
import { MouseEvent, useCallback, useMemo, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { NO_DATA_PLACEHOLDER } from '../../../../../constants/constants';
import { EMAIL_REG_EX } from '../../../../../constants/regex.constants';
import { EntityType } from '../../../../../enums/entity.enum';
import { Team, TeamType } from '../../../../../generated/entity/teams/team';
import { EntityReference } from '../../../../../generated/entity/type';
import { useApplicationStore } from '../../../../../hooks/useApplicationStore';
import { useEntityRules } from '../../../../../hooks/useEntityRules';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../../../utils/EntityUtilClassBase';
import { getDerivedPermissionFlags } from '../../../../../utils/PermissionDerivation';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../utils/ToastUtils';
import { DomainLabel } from '../../../../common/DomainLabel/DomainLabel.component';
import TeamTypeSelect from '../../../../common/TeamTypeSelect/TeamTypeSelect.component';
import { UserTeamSelectableList } from '../../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { PersonaSelectableList } from '../../../../MyData/Persona/PersonaSelectableList/PersonaSelectableList.component';
import { SubscriptionWebhook, TeamsInfoProps } from '../team.interface';
import TeamsSubscription from './TeamsSubscription.component';

const TeamsInfo = ({
  parentTeams,
  isGroupType,
  childTeamsCount,
  entityPermissions,
  currentTeam,
  updateTeamHandler,
  isTeamDeleted,
}: TeamsInfoProps) => {
  const { t } = useTranslation();
  const [isEmailEdit, setIsEmailEdit] = useState<boolean>(false);
  const emailForm = useForm<{ email: string }>({
    defaultValues: { email: '' },
  });
  const [showTypeSelector, setShowTypeSelector] = useState(false);
  const [isLoading, setIsLoading] = useState<boolean>(false);

  const { currentUser } = useApplicationStore();
  const { entityRules } = useEntityRules(EntityType.TEAM);

  const { email, owners, teamType, id, fullyQualifiedName } = useMemo(
    () => currentTeam,
    [currentTeam]
  );

  // Consumer via the `entityPermissions: OperationPermission` prop (raw contract kept per
  // Task 8 rule 2). hasEditPermission (bare EditAll-only) and hasEditOwnerPermission (already
  // used the prioritized helper directly, just not through the shared derivation) are both
  // identical mappings onto canEditAll/canEditOwners.
  const { canEditAll, canEditOwners, canEditDomains } = useMemo(
    () => getDerivedPermissionFlags(entityPermissions, isTeamDeleted),
    [entityPermissions, isTeamDeleted]
  );
  const hasEditPermission = canEditAll;
  // Members inherit the default persona, so only admins set it, even when the
  // owner may edit the rest of the team (ADR:2026-11-03-only-admins-assign-personas).
  const hasEditPersonaPermission =
    hasEditPermission && Boolean(currentUser?.isAdmin);
  // Reassigning a team's domain is EditDomains on the server (EditAll still
  // subsumes it), so gate the domain control on that, not bare EditAll.
  const hasEditDomainPermission = canEditDomains;
  const hasEditOwnerPermission = canEditOwners;

  const isUserPartOfCurrentTeam = useMemo<boolean>(() => {
    return owners?.some((owner) => owner.id === currentUser?.id) ?? false;
  }, [owners, currentUser]);

  // canEditAll already applies `!isTeamDeleted` internally; the outer `&& !isTeamDeleted`
  // here is preserved anyway (not simplified away) because `isUserPartOfCurrentTeam` is an
  // unrelated local boolean, not itself deleted-gated — dropping the outer guard would let a
  // team member on a deleted team see this as editable.
  const hasEditSubscriptionPermission = useMemo(
    () => (canEditAll || isUserPartOfCurrentTeam) && !isTeamDeleted,
    [canEditAll, isUserPartOfCurrentTeam, isTeamDeleted]
  );

  const onEmailSave = async (data: { email: string }) => {
    if (currentTeam) {
      setIsLoading(true);

      const updatedData: Team = {
        ...currentTeam,
        email: isEmpty(data.email) ? undefined : data.email,
      };

      await updateTeamHandler(updatedData);
      setIsLoading(false);
    }
    setIsEmailEdit(false);
  };

  const updateOwner = useCallback(
    async (owners?: EntityReference[]) => {
      if (currentTeam) {
        const updatedData: Team = {
          ...currentTeam,
          owners,
        };

        await updateTeamHandler(updatedData);
      }
    },
    [currentTeam]
  );

  const updateTeamType = async (type: TeamType): Promise<void> => {
    if (currentTeam) {
      const updatedData: Team = {
        ...currentTeam,
        teamType: type,
      };

      await updateTeamHandler(updatedData);

      setShowTypeSelector(false);
    }
  };

  const updateTeamSubscription = async (data?: SubscriptionWebhook) => {
    if (currentTeam) {
      const updatedData: Team = {
        ...currentTeam,
        profile: {
          ...currentTeam.profile,
          subscription: isEmpty(data)
            ? undefined
            : {
                [data?.webhook ?? '']: { endpoint: data?.endpoint },
              },
        },
      };

      await updateTeamHandler(updatedData);
    }
  };

  const handleDefaultPersonaUpdate = useCallback(
    async (defaultPersona?: EntityReference) => {
      try {
        if (currentTeam) {
          const updatedData: Team = {
            ...currentTeam,
            defaultPersona,
          };
          await updateTeamHandler(updatedData);
          showSuccessToast(t('message.persona-updated-successfully'));
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [currentTeam, updateTeamHandler]
  );

  const emailRender = useMemo(
    () => (
      <Box
        align="start"
        className="layout-space layout-space-horizontal d-flex flex-col"
        gap={2}
        itemClassName="layout-space-item">
        <div className="d-flex gap-1">
          <Typography className="text-primary" weight="medium">{`${t(
            'label.email'
          )}`}</Typography>
          {hasEditPermission && (
            <ButtonUtility
              data-testid="edit-email"
              icon={Edit01}
              tooltip={t('label.edit-entity', {
                entity: t('label.email'),
              })}
              onClick={(e: MouseEvent) => {
                // Used to stop click propagation event to parent TeamDetailV1 collapsible panel
                e.stopPropagation();
                emailForm.reset({ email: email ?? '' });
                setIsEmailEdit(true);
              }}
            />
          )}
        </div>
        {isEmailEdit ? (
          // Stops clicks reaching the parent TeamsDetailV1 collapsible panel.
          <div role="presentation" onClick={(e) => e.stopPropagation()}>
            <HookForm
              form={emailForm}
              onSubmit={emailForm.handleSubmit(onEmailSave)}>
              <Box align="start" gap={2}>
                <FormField
                  control={emailForm.control}
                  name="email"
                  rules={{
                    pattern: {
                      value: EMAIL_REG_EX,
                      message: t('message.field-text-is-invalid', {
                        fieldText: t('label.email'),
                      }),
                    },
                  }}>
                  {({ field, fieldState }) => (
                    <Input
                      aria-label={t('label.email')}
                      className="tw:w-48"
                      hint={fieldState.error?.message}
                      inputDataTestId="email-input"
                      isInvalid={fieldState.invalid}
                      placeholder={t('label.enter-entity', {
                        entity: t('label.email-lowercase'),
                      })}
                      size="sm"
                      value={field.value}
                      onBlur={field.onBlur}
                      onChange={field.onChange}
                    />
                  )}
                </FormField>
                <Box align="center" gap={1}>
                  <ButtonUtility
                    color="primary"
                    data-testid="cancel-edit-email"
                    icon={XClose}
                    isDisabled={isLoading}
                    tooltip={t('label.cancel')}
                    onClick={() => setIsEmailEdit(false)}
                  />
                  <ButtonUtility
                    color="primary"
                    data-testid="save-edit-email"
                    icon={Check}
                    isLoading={isLoading}
                    tooltip={t('label.save')}
                    type="submit"
                  />
                </Box>
              </Box>
            </HookForm>
          </div>
        ) : (
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal"
            gap={2}
            itemClassName="layout-space-item">
            <Typography
              className="text-grey-700"
              data-testid="email-value"
              weight="medium">
              {email ?? NO_DATA_PLACEHOLDER}
            </Typography>
          </Box>
        )}
      </Box>
    ),
    [
      email,
      isEmailEdit,
      hasEditPermission,
      isLoading,
      emailForm,
      onEmailSave,
      t,
    ]
  );

  const teamTypeElement = useMemo(() => {
    if (teamType === TeamType.Organization) {
      return null;
    }

    return (
      <>
        <Divider
          className="vertical-divider tw:mx-2 tw:h-12.5"
          orientation="vertical"
        />
        <Box
          align="start"
          className="layout-space layout-space-horizontal d-flex flex-col"
          gap={2}
          itemClassName="layout-space-item">
          <div className="d-flex  gap-2">
            <Typography className="text-primary" weight="medium">
              {`${t('label.type')}`}
            </Typography>
            {hasEditPermission && !showTypeSelector && !isGroupType && (
              <ButtonUtility
                data-testid="edit-team-type-icon"
                icon={Edit01}
                tooltip={t('label.edit-entity', {
                  entity: t('label.team-type'),
                })}
                onClick={(e: MouseEvent) => {
                  // Used to stop click propagation event to parent TeamDetailV1 collapsible panel
                  e.stopPropagation();
                  setShowTypeSelector(true);
                }}
              />
            )}
          </div>

          {showTypeSelector ? (
            <TeamTypeSelect
              handleShowTypeSelector={setShowTypeSelector}
              parentTeamType={
                last(parentTeams)?.teamType ?? TeamType.Organization
              }
              showGroupOption={!childTeamsCount}
              teamType={teamType ?? TeamType.Department}
              updateTeamType={hasEditPermission ? updateTeamType : undefined}
            />
          ) : (
            <Typography
              className="text-grey-700"
              data-testid="team-type"
              weight="medium">
              {teamType}
            </Typography>
          )}
        </Box>
      </>
    );
  }, [
    teamType,
    parentTeams,
    isGroupType,
    childTeamsCount,
    showTypeSelector,
    hasEditPermission,
    updateTeamType,
    setShowTypeSelector,
  ]);

  const personaRender = useMemo(() => {
    if (!isGroupType) {
      return null;
    }

    return (
      <>
        <Divider
          className="vertical-divider tw:mx-2 tw:h-12.5"
          orientation="vertical"
        />
        <Box
          align="start"
          className="layout-space layout-space-horizontal d-flex flex-col"
          gap={2}
          itemClassName="layout-space-item">
          <div className="d-flex gap-2">
            <Typography className="text-primary" weight="medium">
              {t('label.persona')}
            </Typography>
            <PersonaSelectableList
              isDefaultPersona
              hasPermission={hasEditPersonaPermission}
              multiSelect={false}
              selectedPersonas={
                currentTeam.defaultPersona ? [currentTeam.defaultPersona] : []
              }
              onUpdate={handleDefaultPersonaUpdate}
            />
          </div>
          <div className="d-flex items-center" data-testid="team-persona">
            {currentTeam.defaultPersona ? (
              <Link
                className="text-sm"
                to={entityUtilClassBase.getEntityLink(
                  EntityType.PERSONA,
                  currentTeam.defaultPersona.fullyQualifiedName ?? ''
                )}>
                {getEntityName(currentTeam.defaultPersona)}
              </Link>
            ) : (
              <Typography className="text-grey-700" weight="medium">
                {t('message.no-persona-assigned')}
              </Typography>
            )}
          </div>
        </Box>
      </>
    );
  }, [
    isGroupType,
    currentTeam.defaultPersona,
    hasEditPersonaPermission,
    handleDefaultPersonaUpdate,
    t,
  ]);

  return (
    <Box
      align="center"
      className="layout-space layout-space-horizontal teams-info-header-container tw:flex tw:justify-around tw:rounded-xl tw:border-[0.5px] tw:border-primary tw:bg-surface tw:p-5"
      data-testid="teams-info-header"
      gap={0}
      itemClassName="layout-space-item">
      <DomainLabel
        headerLayout
        multiple
        domains={currentTeam?.domains ?? []}
        entityFqn={fullyQualifiedName ?? ''}
        entityId={id ?? ''}
        entityType={EntityType.TEAM}
        hasPermission={hasEditDomainPermission}
        labelClassName="text-primary"
      />
      <Divider
        className="vertical-divider tw:mx-2 tw:h-12.5"
        orientation="vertical"
      />
      {/* The label is drawn here, not by Owner, so it takes this header's
          label colour like Email, Type and Persona beside it. */}
      <Box
        align="start"
        className="layout-space layout-space-horizontal d-flex flex-col"
        gap={2}
        itemClassName="layout-space-item">
        <div className="d-flex gap-2">
          <Typography className="text-primary" weight="medium">
            {t('label.owner-plural')}
          </Typography>
          <UserTeamSelectableList
            hasPermission={Boolean(hasEditOwnerPermission)}
            multiple={{
              user: entityRules.canAddMultipleUserOwners,
              team: entityRules.canAddMultipleTeamOwner,
            }}
            owner={owners}
            onUpdate={updateOwner}
          />
        </div>
        <Owner
          isCompactView={false}
          labelVariant="header"
          owners={owners ?? []}
          showLabel={false}
        />
      </Box>
      <Divider
        className="vertical-divider tw:mx-2 tw:h-12.5"
        orientation="vertical"
      />
      {emailRender}

      <Divider
        className="vertical-divider tw:mx-2 tw:h-12.5"
        orientation="vertical"
      />
      <TeamsSubscription
        hasEditPermission={hasEditSubscriptionPermission}
        subscription={currentTeam.profile?.subscription}
        updateTeamSubscription={updateTeamSubscription}
      />
      {teamTypeElement}

      {personaRender}

      <Divider
        className="vertical-divider tw:mx-2 tw:h-12.5"
        orientation="vertical"
      />

      <Box
        align="start"
        className="layout-space layout-space-horizontal d-flex flex-col"
        gap={2}
        itemClassName="layout-space-item">
        <Typography
          className="text-primary d-flex items-center"
          weight="medium">
          {t('label.total-user-plural')}
          <Tooltip
            arrow
            excludeTriggerFromTabOrder
            title={t('message.team-distinct-user-description')}
            triggerClassName="tw:inline-flex">
            <InfoCircle
              className="tw:mx-1 tw:shrink-0 tw:text-quaternary"
              data-testid="helper-icon"
              size={14}
            />
          </Tooltip>
        </Typography>

        <Typography
          className="text-grey-700"
          data-testid="team-user-count"
          weight="medium">
          {currentTeam.userCount}
        </Typography>
      </Box>
    </Box>
  );
};

export default TeamsInfo;
