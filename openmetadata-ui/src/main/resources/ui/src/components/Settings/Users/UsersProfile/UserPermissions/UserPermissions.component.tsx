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
  Card,
  Divider,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import React, { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../../enums/entity.enum';
import {
  DirectRolePermission,
  getMyPermissionDebugInfo,
  getPermissionDebugInfo,
  InheritedPermission,
  PermissionDebugInfo,
  PolicyInfo,
  RolePermission,
  RuleInfo,
  TeamPermission,
} from '../../../../../rest/permissionAPI';
import { getLayoutGutter } from '../../../../../utils/common/layout.utils';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import {
  getEntityDetailsPath,
  getPolicyWithFqnPath,
  getRoleWithFqnPath,
  getTeamsWithFqnPath,
} from '../../../../../utils/RouterUtils';
import { getSettingsLink } from '../../../../../utils/SettingsModalLinkUtils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import Loader from '../../../../common/Loader/Loader';

interface UserPermissionsProps {
  username: string;
  isLoggedInUser: boolean;
}

const UserPermissions: React.FC<UserPermissionsProps> = ({
  username,
  isLoggedInUser,
}) => {
  const { t } = useTranslation();
  const [loading, setLoading] = useState(true);
  const [permissionInfo, setPermissionInfo] = useState<PermissionDebugInfo>();

  const getEntityLink = (entityType: string, fqn: string) => {
    switch (entityType) {
      case EntityType.POLICY:
        return getSettingsLink(getPolicyWithFqnPath(fqn));
      case EntityType.ROLE:
        return getSettingsLink(getRoleWithFqnPath(fqn));
      case EntityType.TEAM:
        return getSettingsLink(getTeamsWithFqnPath(fqn));
      default:
        return getEntityDetailsPath(entityType as EntityType, fqn);
    }
  };

  const fetchPermissions = async () => {
    setLoading(true);
    try {
      const response = isLoggedInUser
        ? await getMyPermissionDebugInfo()
        : await getPermissionDebugInfo(username);
      setPermissionInfo(response.data);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchPermissions();
  }, [username, isLoggedInUser]);

  const renderRule = (rule: RuleInfo, index: number) => (
    <div
      className="rule-item tw:mb-2 tw:rounded-sm tw:bg-secondary tw:p-3"
      key={index}>
      <Box
        inline
        align="stretch"
        className="layout-space tw:w-full"
        direction="col"
        gap={2}
        itemClassName="layout-space-item">
        <Box
          inline
          align="center"
          className="layout-space layout-space-horizontal"
          gap={2}
          itemClassName="layout-space-item">
          <Typography weight="semibold">{rule.name}</Typography>
          <Badge
            className="tw:inline-flex tw:mr-2 tw:mb-1"
            color={rule.effect === 'ALLOW' ? 'success' : 'error'}
            size="sm"
            type="color">
            {rule.effect}
          </Badge>
        </Box>
        {!isEmpty(rule.operations) && (
          <div>
            <Typography color="secondary">
              {t('label.operation-plural')}:{' '}
            </Typography>
            {rule.operations.map((op) => (
              <Badge
                className="tw:inline-flex tw:mb-1 tw:mr-1"
                color="gray"
                key={op}
                size="sm"
                type="color">
                {op}
              </Badge>
            ))}
          </div>
        )}
        {!isEmpty(rule.resources) && (
          <div>
            <Typography color="secondary">
              {t('label.resource-plural')}:{' '}
            </Typography>
            {rule.resources.map((res) => (
              <Badge
                className="tw:inline-flex tw:mb-1 tw:mr-1"
                color="gray"
                key={res}
                size="sm"
                type="color">
                {res}
              </Badge>
            ))}
          </div>
        )}
        {rule.condition && (
          <div>
            <Typography color="secondary">{t('label.condition')}: </Typography>
            <Typography>
              <code>{rule.condition}</code>
            </Typography>
          </div>
        )}
      </Box>
    </div>
  );

  const renderPolicy = (policy: PolicyInfo, index: number) => {
    const nonAllowPolicyColor = policy.effect === 'DENY' ? 'error' : 'warning';
    const policyTagColor =
      policy.effect === 'ALLOW' ? 'success' : nonAllowPolicyColor;

    return (
      <Accordion allowsMultipleExpanded className="policy-collapse" key={index}>
        <AccordionItem id={String(index)} key={index}>
          <Box align="center" gap={2}>
            <AccordionHeader
              aria-label={t('label.entity-detail-plural', {
                entity: getEntityName(policy.policy),
              })}
              className="tw:w-auto">
              {null}
            </AccordionHeader>
            <Box className="tw:min-w-0 tw:flex-1">
              <Box
                inline
                align="center"
                className="layout-space layout-space-horizontal"
                gap={2}
                itemClassName="layout-space-item">
                <Link
                  to={getEntityLink(
                    'policy',
                    policy.policy.fullyQualifiedName || ''
                  )}>
                  {getEntityName(policy.policy)}
                </Link>
                <Badge
                  className="tw:inline-flex tw:mr-2"
                  color={policyTagColor}
                  size="sm"
                  type="color">
                  {policy.effect}
                </Badge>
                <Typography color="secondary">
                  <span>{policy.rules.length}</span>
                  {t('label.rule-lowercase-plural')}
                </Typography>
              </Box>
            </Box>
          </Box>
          <AccordionPanel>
            <div className="rules-container tw:max-h-100 tw:overflow-y-auto">
              {policy.rules.map((rule, ruleIndex) =>
                renderRule(rule, ruleIndex)
              )}
            </div>
          </AccordionPanel>
        </AccordionItem>
      </Accordion>
    );
  };

  const renderDirectRoles = () => {
    if (isEmpty(permissionInfo?.directRoles)) {
      return null;
    }

    return (
      <Card className="tw:mb-4">
        <Card.Header title={t('label.direct-role-plural')} />
        <Card.Content>
          {permissionInfo?.directRoles.map(
            (rolePermission: DirectRolePermission) => (
              <div className="tw:mb-4" key={rolePermission.role.id}>
                <Box
                  inline
                  align="center"
                  className="layout-space layout-space-horizontal tw:mb-2"
                  gap={2}
                  itemClassName="layout-space-item">
                  <Typography weight="semibold">{t('label.role')}: </Typography>
                  <Link
                    to={getEntityLink(
                      'role',
                      rolePermission.role.fullyQualifiedName || ''
                    )}>
                    {getEntityName(rolePermission.role)}
                  </Link>
                </Box>
                {rolePermission.policies.map((policy, policyIndex) =>
                  renderPolicy(policy, policyIndex)
                )}
              </div>
            )
          )}
        </Card.Content>
      </Card>
    );
  };

  const renderRolePermission = (
    rolePermission: RolePermission,
    index: number
  ) => (
    <div className="tw:mb-4" key={index}>
      <Box
        inline
        align="stretch"
        className="layout-space tw:w-full"
        direction="col"
        gap={2}
        itemClassName="layout-space-item">
        <Box
          inline
          align="center"
          className="layout-space layout-space-horizontal"
          gap={2}
          itemClassName="layout-space-item">
          <Typography weight="semibold">{t('label.role') + ': '}</Typography>
          <Link
            to={getEntityLink(
              'role',
              rolePermission.role.fullyQualifiedName || ''
            )}>
            {getEntityName(rolePermission.role)}
          </Link>
          {rolePermission.isDefaultRole && (
            <Badge
              className="tw:inline-flex tw:mr-2"
              color="blue"
              size="sm"
              type="color">
              {t('label.default-role')}
            </Badge>
          )}
        </Box>
        <Typography color="secondary">
          {t('label.inherited-from')}:{' '}
          <span>{rolePermission.inheritedFrom}</span>
        </Typography>
        {rolePermission.policies.map((policy, policyIndex) =>
          renderPolicy(policy, policyIndex)
        )}
      </Box>
    </div>
  );

  const renderTeamPermissions = () => {
    if (isEmpty(permissionInfo?.teamPermissions)) {
      return null;
    }

    return (
      <Card className="tw:mb-4">
        <Card.Header title={t('label.team-permission-plural')} />
        <Card.Content>
          {permissionInfo?.teamPermissions.map(
            (teamPermission: TeamPermission, teamIndex: number) => (
              <div
                className="team-permission tw:mb-6 tw:pb-4"
                key={teamPermission.team.id}>
                <Box
                  inline
                  align="stretch"
                  className="layout-space tw:w-full"
                  direction="col"
                  gap={2}
                  itemClassName="layout-space-item">
                  <Box
                    inline
                    align="center"
                    className="layout-space layout-space-horizontal"
                    gap={2}
                    itemClassName="layout-space-item">
                    <Typography weight="semibold">
                      {t('label.team')}:{' '}
                    </Typography>
                    <Link
                      to={getEntityLink(
                        'team',
                        teamPermission.team.fullyQualifiedName || ''
                      )}>
                      {getEntityName(teamPermission.team)}
                    </Link>
                    <Badge
                      className="tw:inline-flex tw:mr-2"
                      color="gray"
                      size="sm"
                      type="color">
                      {teamPermission.teamType}
                    </Badge>
                    {teamPermission.hierarchyLevel > 0 && (
                      <>
                        <Badge
                          className="tw:inline-flex tw:mr-2"
                          color="warning"
                          size="sm"
                          type="color">
                          {t('label.level')}{' '}
                          <span>{teamPermission.hierarchyLevel}</span>
                          {t('label.inherited')}
                        </Badge>
                      </>
                    )}
                  </Box>

                  {!isEmpty(teamPermission.teamHierarchy) &&
                    teamPermission.teamHierarchy.length > 1 && (
                      <div>
                        <Typography color="secondary">
                          {t('label.hierarchy') + ': '}
                        </Typography>
                        {teamPermission.teamHierarchy.map((team, idx) => (
                          <React.Fragment key={team.id}>
                            <Link
                              to={getEntityLink(
                                'team',
                                team.fullyQualifiedName || ''
                              )}>
                              {getEntityName(team)}
                            </Link>
                            {idx < teamPermission.teamHierarchy.length - 1 &&
                              ' → '}
                          </React.Fragment>
                        ))}
                      </div>
                    )}

                  {!isEmpty(teamPermission.rolePermissions) && (
                    <div className="tw:mt-2">
                      <Typography className="tw:mb-2" weight="semibold">
                        {t('label.team-role-plural')}:{' '}
                      </Typography>
                      {teamPermission.rolePermissions.map(
                        (rolePermission, roleIndex) =>
                          renderRolePermission(rolePermission, roleIndex)
                      )}
                    </div>
                  )}

                  {!isEmpty(teamPermission.directPolicies) && (
                    <div className="tw:mt-2">
                      <Typography className="tw:mb-2" weight="semibold">
                        {t('label.direct-team-policy-plural')}:{' '}
                      </Typography>
                      {teamPermission.directPolicies.map(
                        (policy, policyIndex) =>
                          renderPolicy(policy, policyIndex)
                      )}
                    </div>
                  )}
                </Box>
                {teamIndex <
                  (permissionInfo?.teamPermissions.length ?? 0) - 1 && (
                  <Divider className="team-permission-divider tw:my-6" />
                )}
              </div>
            )
          )}
        </Card.Content>
      </Card>
    );
  };

  const renderInheritedPermissions = () => {
    if (isEmpty(permissionInfo?.inheritedPermissions)) {
      return null;
    }

    return (
      <Card className="tw:mb-4">
        <Card.Header title={t('label.other-inherited-permission-plural')} />
        <Card.Content>
          {permissionInfo?.inheritedPermissions.map(
            (inherited: InheritedPermission) => (
              <div
                className="tw:mb-4"
                key={`${inherited.permissionType}-${
                  inherited.source?.id ?? 'none'
                }`}>
                <Box
                  inline
                  align="stretch"
                  className="layout-space tw:w-full"
                  direction="col"
                  gap={2}
                  itemClassName="layout-space-item">
                  <Box
                    inline
                    align="center"
                    className="layout-space layout-space-horizontal"
                    gap={2}
                    itemClassName="layout-space-item">
                    <Typography weight="semibold">
                      {t('label.type') + ': '}
                    </Typography>
                    <Badge
                      className="tw:inline-flex tw:mr-2"
                      color="purple"
                      size="sm"
                      type="color">
                      {t(`label.${inherited.permissionType.toLowerCase()}`) ||
                        inherited.permissionType}
                    </Badge>
                  </Box>
                  <Typography>{inherited.description}</Typography>
                  {inherited.source && (
                    <div>
                      <Typography color="secondary">
                        {t('label.source') + ': '}
                      </Typography>
                      <Link
                        to={getEntityLink(
                          inherited.source.type || '',
                          inherited.source.fullyQualifiedName || ''
                        )}>
                        {getEntityName(inherited.source)}
                      </Link>
                    </div>
                  )}
                  {inherited.policies.map((policy, policyIndex) =>
                    renderPolicy(policy, policyIndex)
                  )}
                </Box>
              </div>
            )
          )}
        </Card.Content>
      </Card>
    );
  };

  const renderSummary = () => {
    if (!permissionInfo?.summary) {
      return null;
    }

    const { summary } = permissionInfo;

    return (
      <Card className="tw:mb-4">
        <Card.Header title={t('label.permission-summary')} />
        <Card.Content>
          <Grid
            className="layout-row layout-grid"
            style={{ ...getLayoutGutter(16, 16) }}>
            <Grid.Item className="layout-column" span={8}>
              <Box
                inline
                align="stretch"
                className="layout-space"
                direction="col"
                gap={2}
                itemClassName="layout-space-item">
                <Typography color="secondary">
                  {t('label.total-role-plural')}
                </Typography>
                <Typography as="h4">{summary.totalRoles}</Typography>
                <Typography color="secondary">
                  <span>{summary.directRoles}</span>{' '}
                  {t('label.direct-lowercase')}
                  {', '}
                  <span>{summary.inheritedRoles}</span> {t('label.inherited')}
                </Typography>
              </Box>
            </Grid.Item>
            <Grid.Item className="layout-column" span={8}>
              <Box
                inline
                align="stretch"
                className="layout-space"
                direction="col"
                gap={2}
                itemClassName="layout-space-item">
                <Typography color="secondary">
                  {t('label.policy-plural')}
                </Typography>
                <Typography as="h4">{summary.totalPolicies}</Typography>
                <Typography color="secondary">
                  {summary.totalRules} {t('label.rule-lowercase-plural')}
                </Typography>
              </Box>
            </Grid.Item>
            <Grid.Item className="layout-column" span={8}>
              <Box
                inline
                align="stretch"
                className="layout-space"
                direction="col"
                gap={2}
                itemClassName="layout-space-item">
                <Typography color="secondary">
                  {t('label.team-plural')}
                </Typography>
                <Typography as="h4">{summary.teamCount}</Typography>
                <Typography color="secondary">
                  {t('label.max-hierarchy-depth')}:{' '}
                  <span>{summary.maxHierarchyDepth}</span>
                </Typography>
              </Box>
            </Grid.Item>
          </Grid>

          {!isEmpty(summary.effectiveOperations) && (
            <div className="tw:mt-4">
              <Typography weight="semibold">
                {t('label.allowed-operation-plural') + ': '}
              </Typography>
              <div className="tw:mt-1">
                {summary.effectiveOperations.map((op) => (
                  <Badge
                    className="tw:inline-flex tw:mr-1 tw:mb-1"
                    color="success"
                    key={op}
                    size="sm"
                    type="color">
                    {op}
                  </Badge>
                ))}
              </div>
            </div>
          )}

          {!isEmpty(summary.deniedOperations) && (
            <div className="tw:mt-4">
              <Typography weight="semibold">
                {t('label.denied-operation-plural') + ': '}
              </Typography>
              <div className="tw:mt-1">
                {summary.deniedOperations.map((op) => (
                  <Badge
                    className="tw:inline-flex tw:mr-1 tw:mb-1"
                    color="error"
                    key={op}
                    size="sm"
                    type="color">
                    {op}
                  </Badge>
                ))}
              </div>
            </div>
          )}
        </Card.Content>
      </Card>
    );
  };

  if (loading) {
    return (
      <Box align="center" className="tw:min-h-100" justify="center">
        <Loader />
      </Box>
    );
  }

  return (
    <div className="user-permissions-container tw:max-w-300 tw:p-4">
      {renderSummary()}
      {renderDirectRoles()}
      {renderTeamPermissions()}
      {renderInheritedPermissions()}
    </div>
  );
};

export default UserPermissions;
