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
import type { SettingsNavigateOptions } from '../../../../../../utils/SettingsHistory.utils';

import {
  Box,
  Button,
  ButtonUtility,
  Card,
  ConfirmPopover,
  Dropdown,
  Input,
  Table,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Edit01 as Edit,
  Plus,
  Teams,
  Trash01 as Delete,
  User01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import React, {
  FC,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { createPortal } from 'react-dom';
import { useTranslation } from 'react-i18next';
import { NO_PERMISSION_FOR_ACTION } from '../../../../../../constants/HelperTextUtil';
import { usePermissionProvider } from '../../../../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../../../enums/permissions.enum';
import { Policy } from '../../../../../../generated/entity/policies/policy';
import { Role } from '../../../../../../generated/entity/teams/role';
import { EntityReference } from '../../../../../../generated/entity/type';
import { useAuth } from '../../../../../../hooks/authHooks';
import { useSettingsHash } from '../../../../../../hooks/useSettingsHash';
import { getRoleByName, patchRole } from '../../../../../../rest/rolesAPIV1';
import {
  getTeamByName,
  patchTeamDetail,
} from '../../../../../../rest/teamsAPI';
import { getUserById, updateUserDetail } from '../../../../../../rest/userAPI';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { t as translate } from '../../../../../../utils/i18next/LocalUtil';
import { getDerivedPermissionFlags } from '../../../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../../../utils/PermissionsUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import CopyButton from '../../../../../common/CopyButton/CopyButton';
import DeleteEntityPopover from '../../../../../common/DeleteWidget/DeleteEntityPopover';
import NoDataPlaceholder from '../../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../../../../common/Loader/Loader';
import RichTextEditor from '../../../../../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../../../../common/RichTextEditor/RichTextEditor.interface';
import RichTextEditorPreviewerV1 from '../../../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import { profileHash } from '../members/profileHash.utils';
import type { AccessControlView } from './AccessControl.types';
import { getCountLabel } from './AccessControl.utils';
import AccessControlAddPolicyForm from './AccessControlAddPolicyForm';
import { RoleAccess } from './RoleAccess';
import { RoleAssignment } from './RoleAssignment';

type RoleTab = 'matrix' | 'rules' | 'members';
type DetailColumnId = 'name' | 'description' | 'actions';
type DetailColumn = { id: DetailColumnId; label: string; className?: string };

// ─── Description cell renderer ────────────────────────────────────────────────

const DescriptionCell: FC<{ value: string | undefined }> = ({ value }) => {
  if (value) {
    return <RichTextEditorPreviewerV1 markdown={value} />;
  }

  return (
    <Typography className="tw:text-tertiary" size="text-sm">
      --
    </Typography>
  );
};

// ─── Cell renderer (outside component to keep component complexity low) ────────

interface RenderEntityCellContext {
  parentName: string;
  onNavigateToDetail?: (item: EntityReference) => void;
}

const renderEntityCell = (
  item: EntityReference,
  colId: DetailColumnId,
  showRemove: boolean,
  canEditAll: boolean,
  isLoadingOnSave: boolean,
  onRemove: (item: EntityReference) => Promise<boolean>,
  ctx: RenderEntityCellContext
) => {
  const { parentName, onNavigateToDetail } = ctx;
  if (colId === 'name') {
    const name = getEntityName(item);
    if (onNavigateToDetail) {
      return (
        <Button
          ellipsis
          className="tw:max-w-58"
          color="link-color"
          data-testid={`link-${name}`}
          onPress={() => onNavigateToDetail(item)}>
          {name}
        </Button>
      );
    }

    return (
      <Typography ellipsis weight="medium">
        {name}
      </Typography>
    );
  }

  if (colId === 'description') {
    return <DescriptionCell value={item.description} />;
  }

  if (colId === 'actions' && showRemove) {
    return (
      <ConfirmPopover
        confirmText={translate('label.remove')}
        data-testid="remove-entity-popover"
        description={translate(
          'message.are-you-sure-you-want-to-remove-child-from-parent',
          { child: getEntityName(item), parent: parentName }
        )}
        title={translate('label.remove-entity', {
          entity: getEntityName(item),
        })}
        onConfirm={() => onRemove(item)}>
        {item.type === EntityType.POLICY ? (
          <Button
            color="secondary"
            data-testid={`remove-${getEntityName(item)}`}
            isDisabled={!canEditAll || isLoadingOnSave}
            size="sm">
            {translate('label.access-remove-from-role')}
          </Button>
        ) : (
          <ButtonUtility
            data-testid={`remove-${getEntityName(item)}`}
            icon={Delete}
            isDisabled={!canEditAll || isLoadingOnSave}
            size="lg"
            tooltip={translate('label.remove')}
            tooltipPlacement="left"
          />
        )}
      </ConfirmPopover>
    );
  }

  return null;
};

// ─── Sub-component for entity table ───────────────────────────────────────────

interface EntityTableProps {
  ariaLabel: string;
  canEditAll: boolean;
  columns: DetailColumn[];
  emptyIcon: ReactNode;
  emptyTitle: string;
  isLoadingOnSave: boolean;
  items: EntityReference[] | undefined;
  parentName: string;
  showRemove: boolean;
  onNavigateToDetail?: (item: EntityReference) => void;
  onRemove: (item: EntityReference) => Promise<boolean>;
}

const EntityTable: FC<EntityTableProps> = ({
  ariaLabel,
  canEditAll,
  columns,
  emptyIcon,
  emptyTitle,
  isLoadingOnSave,
  items,
  parentName,
  showRemove,
  onNavigateToDetail,
  onRemove,
}) => (
  <Table aria-label={ariaLabel} className="tw:table-fixed" size="compact">
    <Table.Header columns={columns}>
      {(col) => (
        <Table.Head
          className={col.className}
          id={col.id}
          isRowHeader={col.id === 'name'}
          key={col.id}
          label={col.label}
        />
      )}
    </Table.Header>
    <Table.Body
      dependencies={[
        showRemove,
        canEditAll,
        isLoadingOnSave,
        onRemove,
        parentName,
      ]}
      items={items ?? []}
      renderEmptyState={() => (
        <Box
          align="center"
          className="tw:relative tw:min-h-60"
          justify="center">
          <NoDataPlaceholder icon={emptyIcon} title={emptyTitle} />
        </Box>
      )}>
      {(item) => (
        <Table.Row
          columns={columns}
          data-testid={getEntityName(item)}
          dependencies={[
            showRemove,
            canEditAll,
            isLoadingOnSave,
            onRemove,
            parentName,
          ]}
          id={item.fullyQualifiedName ?? item.name ?? item.id}
          key={item.fullyQualifiedName ?? item.name ?? item.id}>
          {(col) => (
            <Table.Cell className={col.className} key={col.id}>
              {renderEntityCell(
                item,
                col.id as DetailColumnId,
                showRemove,
                canEditAll,
                isLoadingOnSave,
                onRemove,
                { parentName, onNavigateToDetail }
              )}
            </Table.Cell>
          )}
        </Table.Row>
      )}
    </Table.Body>
  </Table>
);

// ─── Inline description editor ─────────────────────────────────────────────────

interface InlineDescriptionEditorProps {
  canEdit: boolean;
  description: string | undefined;
  isSaving: boolean;
  editorRef: React.RefObject<EditorContentRef>;
  isEditing: boolean;
  onStartEdit: () => void;
  onCancel: () => void;
  onSave: () => void;
  t: ReturnType<typeof useTranslation>['t'];
}

const InlineDescriptionEditor: FC<InlineDescriptionEditorProps> = ({
  canEdit,
  description,
  isSaving,
  editorRef,
  isEditing,
  onStartEdit,
  onCancel,
  onSave,
  t,
}) => (
  <Box className="tw:mb-4" direction="col" gap={2}>
    <Box align="center" direction="row" gap={2}>
      <Typography className="tw:text-primary" weight="medium">
        {t('label.description')}
      </Typography>
      {canEdit && !isEditing && (
        <ButtonUtility
          data-testid="edit-description-btn"
          icon={Edit}
          tooltip={String(
            t('label.edit-entity', { entity: t('label.description') })
          )}
          tooltipPlacement="right"
          onPress={onStartEdit}
        />
      )}
    </Box>

    {isEditing ? (
      <Box data-testid="edit-description-modal" direction="col" gap={2}>
        <RichTextEditor
          className="new-form-style"
          initialValue={description ?? ''}
          ref={editorRef}
        />
        <Box direction="row" gap={2} justify="end">
          <Button
            color="tertiary"
            isDisabled={isSaving}
            size="sm"
            onPress={onCancel}>
            {t('label.cancel')}
          </Button>
          <Button
            color="primary"
            isLoading={isSaving}
            size="sm"
            onPress={onSave}>
            {t('label.save')}
          </Button>
        </Box>
      </Box>
    ) : (
      <DescriptionCell value={description} />
    )}
  </Box>
);

// ─── Rename input rendered inside the page header ─────────────────────────────

interface RenameHeaderInputProps {
  isSaving: boolean;
  value: string;
  onChange: (v: string) => void;
  onCancel: () => void;
  onSave: () => void;
  t: ReturnType<typeof useTranslation>['t'];
}

const RenameHeaderInput: FC<RenameHeaderInputProps> = ({
  isSaving,
  value,
  onChange,
  onCancel,
  onSave,
  t,
}) => {
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    inputRef.current?.focus();
  }, []);

  return (
    <Box align="center" direction="row" gap={2}>
      <Input
        aria-label={t('label.display-name')}
        className="tw:text-lg tw:font-bold"
        data-testid="rename-input"
        ref={inputRef}
        value={value}
        onChange={onChange}
      />
      <Button
        color="tertiary"
        isDisabled={isSaving}
        size="sm"
        onPress={onCancel}>
        {t('label.cancel')}
      </Button>
      <Button
        color="primary"
        isDisabled={!value.trim()}
        isLoading={isSaving}
        size="sm"
        onPress={onSave}>
        {t('label.save')}
      </Button>
    </Box>
  );
};

// ─── Main component ───────────────────────────────────────────────────────────

function recipientsLabel(
  role: Role,
  t: ReturnType<typeof useTranslation>['t']
) {
  if (role.teams?.some((team) => team.name === 'Organization')) {
    return t('label.everyone');
  }

  return (
    [...(role.teams ?? []), ...(role.users ?? [])]
      .map(getEntityName)
      .join(', ') || t('label.access-none')
  );
}
interface AccessControlRoleDetailProps {
  fqn: string;
  onNavigate: (
    view: AccessControlView,
    options?: SettingsNavigateOptions
  ) => void;
  tabHost?: HTMLDivElement | null;
  canAddPolicy?: boolean;
  onDescription?: (value: string) => void;
  onRename?: (newDisplayName: string) => void;
  onSetHeaderActions?: (actions: React.ReactNode) => void;
  onSetHeaderTitleInput?: (titleInput: React.ReactNode) => void;
  onSetHeaderTitleSuffix?: (titleSuffix: React.ReactNode) => void;
}

function soleOrganization(role: Role) {
  const organization =
    role.teams?.length === 1 &&
    !role.users?.length &&
    role.teams[0].name === 'Organization'
      ? role.teams[0]
      : undefined;

  return organization;
}

const AccessControlRoleDetail: React.FC<AccessControlRoleDetailProps> = ({
  fqn,
  tabHost,
  canAddPolicy,
  onDescription,
  onNavigate,
  onRename,
  onSetHeaderActions,
  onSetHeaderTitleInput,
  onSetHeaderTitleSuffix,
}) => {
  const { t } = useTranslation();
  const { isAdminUser } = useAuth();
  const { getEntityPermissionByFqn } = usePermissionProvider();
  const { goTo } = useSettingsHash();

  const [role, setRole] = useState<Role>();
  const [isLoading, setIsLoading] = useState(true);
  const [isLoadingOnSave, setIsLoadingOnSave] = useState(false);
  const [creating, setCreating] = useState(false);
  const [ruleCount, setRuleCount] = useState<number>();
  const [activeTab, setActiveTab] = useState<RoleTab>('matrix');
  const [rolePermission, setRolePermission] =
    useState<OperationPermission | null>(null);
  // Inline description editing
  const [isEditingDesc, setIsEditingDesc] = useState(false);
  const [isSavingDesc, setIsSavingDesc] = useState(false);
  const descEditorRef = useRef<EditorContentRef>(null);

  // Inline rename via page header
  const [isRenameOpen, setIsRenameOpen] = useState(false);
  const [renameValue, setRenameValue] = useState('');
  const [isSavingRename, setIsSavingRename] = useState(false);

  const columns = useMemo<DetailColumn[]>(
    () => [
      { id: 'name', label: t('label.name'), className: 'tw:w-60' },
      { id: 'description', label: t('label.description') },
      { id: 'actions', label: t('label.action-plural'), className: 'tw:w-20' },
    ],
    [t]
  );

  const fetchRole = useCallback(async () => {
    setIsLoading(true);
    try {
      const data = await getRoleByName(fqn, 'policies,teams,users');
      setRole(data);
      onRename?.(getEntityName(data));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  }, [fqn, onRename]);

  useEffect(() => {
    fetchRole();
  }, [fetchRole]);

  useEffect(() => {
    getEntityPermissionByFqn(ResourceEntity.ROLE, fqn).then(setRolePermission);
  }, [fqn, getEntityPermissionByFqn]);

  const { canEditAll, canDelete } = getDerivedPermissionFlags(
    rolePermission ?? DEFAULT_ENTITY_PERMISSION
  );

  useEffect(() => {
    onDescription?.(role?.description ?? '');
  }, [role?.description, onDescription]);
  const renderRuleMenu = useCallback(
    (role: Role) => (
      <>
        {' '}
        {!isRenameOpen &&
          !creating &&
          Boolean(role.policies?.length || (canAddPolicy && canEditAll)) && (
            <Dropdown.Root>
              <Button data-testid="role-add-rule" iconLeading={Plus} size="xs">
                {t('label.ontology-add-rule')}
              </Button>
              <Dropdown.Popover className="tw:w-80" placement="bottom end">
                <Dropdown.Menu
                  aria-label={t('label.access-which')}
                  selectionMode="none">
                  <Dropdown.Section>
                    <Dropdown.SectionHeader className="tw:px-2.5 tw:py-1.5 tw:text-tertiary tw:text-xs">
                      {t('label.access-which')}
                    </Dropdown.SectionHeader>
                    {(role.policies ?? []).map((item) => (
                      <Dropdown.Item
                        id={item.id}
                        key={item.id}
                        textValue={getEntityName(item)}
                        onAction={() =>
                          onNavigate({
                            type: 'policies-rule',
                            fqn: item.fullyQualifiedName ?? item.name ?? '',
                            name: getEntityName(item),
                          })
                        }>
                        {getEntityName(item)}
                      </Dropdown.Item>
                    ))}
                    {canAddPolicy && canEditAll ? (
                      <Dropdown.Item
                        id="new-policy"
                        textValue={t('label.add-entity', {
                          entity: t('label.policy'),
                        })}
                        onAction={() => setCreating(true)}>
                        {t('label.add-entity', { entity: t('label.policy') })}
                      </Dropdown.Item>
                    ) : null}
                  </Dropdown.Section>
                </Dropdown.Menu>
              </Dropdown.Popover>
            </Dropdown.Root>
          )}
      </>
    ),
    [canAddPolicy, canEditAll, creating, isRenameOpen, onNavigate, t]
  );
  const handleSaveRename = useCallback(async () => {
    if (!role || !renameValue.trim()) {
      return;
    }

    const updatedRole = { ...role, displayName: renameValue.trim() };

    setIsSavingRename(true);
    try {
      await patchRole(compare(role, updatedRole), role.id);
      setIsRenameOpen(false);
      onRename?.(renameValue.trim());
      showSuccessToast(
        t('server.entity-updated-success', { entity: t('label.role') })
      );
      await fetchRole();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSavingRename(false);
    }
  }, [role, renameValue, t, fetchRole, onRename]);

  const handleAfterDeleteRole = useCallback(
    () => onNavigate({ type: 'roles' }, { replace: true }),
    [onNavigate]
  );

  // Inject rename/delete actions + optional inline title into the page header.
  useEffect(() => {
    if (!role) {
      return;
    }

    const titleInputNode: React.ReactNode = isRenameOpen ? (
      <RenameHeaderInput
        isSaving={isSavingRename}
        t={t}
        value={renameValue}
        onCancel={() => {
          setIsRenameOpen(false);
          setRenameValue('');
        }}
        onChange={setRenameValue}
        onSave={handleSaveRename}
      />
    ) : undefined;

    const titleSuffixNode: React.ReactNode = isRenameOpen ? undefined : (
      <Box align="center" className="tw:h-7" direction="row" gap={1}>
        <ButtonUtility
          data-testid="rename-role-btn"
          icon={Edit}
          isDisabled={!canEditAll}
          size="lg"
          tooltip={String(
            canEditAll ? t('label.rename') : t(NO_PERMISSION_FOR_ACTION)
          )}
          tooltipPlacement="right"
          onPress={() => {
            setRenameValue(role.displayName || role.name || '');
            setIsRenameOpen(true);
          }}
        />
        <CopyButton
          testId="copy-link-btn"
          tooltip={t('label.copy-item', { item: t('label.url-uppercase') })}
          tooltipPlacement="right"
          value={window.location.href}
        />
      </Box>
    );

    const deleteButtonNode: React.ReactNode = isRenameOpen ? undefined : (
      <DeleteEntityPopover
        afterDeleteAction={handleAfterDeleteRole}
        allowSoftDelete={false}
        data-testid="delete-role-popover"
        entityId={role.id}
        entityName={getEntityName(role)}
        entityType={EntityType.ROLE}>
        <ButtonUtility
          data-testid="delete-role-btn"
          icon={Delete}
          isDisabled={!canDelete}
          size="lg"
          tooltip={String(
            canDelete ? t('label.delete') : t(NO_PERMISSION_FOR_ACTION)
          )}
          tooltipPlacement="left"
        />
      </DeleteEntityPopover>
    );

    onSetHeaderTitleSuffix?.(titleSuffixNode);
    onSetHeaderActions?.(
      <>
        {deleteButtonNode}
        {renderRuleMenu(role)}
      </>
    );
    onSetHeaderTitleInput?.(titleInputNode);
  }, [
    role,
    renderRuleMenu,
    canEditAll,
    canDelete,
    isRenameOpen,
    renameValue,
    isSavingRename,
    handleSaveRename,
    handleAfterDeleteRole,
    t,
    onSetHeaderActions,
    onSetHeaderTitleInput,
    onSetHeaderTitleSuffix,
  ]);

  const handleSaveDescription = useCallback(async () => {
    if (!role || !descEditorRef.current) {
      return;
    }

    const newDescription = descEditorRef.current.getEditorContent();
    const updatedRole = { ...role, description: newDescription };

    setIsSavingDesc(true);
    try {
      await patchRole(compare(role, updatedRole), role.id);
      setIsEditingDesc(false);
      showSuccessToast(
        t('server.entity-updated-success', { entity: t('label.role') })
      );
      await fetchRole();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSavingDesc(false);
    }
  }, [role, t, fetchRole]);

  const handleRemovePolicy = useCallback(
    async (policyRef: EntityReference) => {
      if (!role) {
        return false;
      }

      const updatedRole = {
        ...role,
        policies: (role.policies ?? []).filter((p) => p.id !== policyRef.id),
      };

      setIsLoadingOnSave(true);
      try {
        await patchRole(compare(role, updatedRole), role.id);
        setRole(updatedRole);
        showSuccessToast(
          t('server.entity-updated-success', { entity: t('label.role') })
        );

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      } finally {
        setIsLoadingOnSave(false);
      }
    },
    [role, t]
  );

  const handleRemoveUser = useCallback(
    async (userRef: EntityReference) => {
      if (!role) {
        return false;
      }

      const userId = userRef.id;

      if (!userId) {
        return false;
      }

      setIsLoadingOnSave(true);
      try {
        const user = await getUserById(userId, { fields: 'roles' });
        const updatedUser = {
          ...user,
          roles: (user.roles ?? []).filter((r) => r.id !== role.id),
        };
        // eslint-disable-next-line openmetadata-imports/review-sequential-api-calls -- patch needs entity fetched above
        await updateUserDetail(userId, compare(user, updatedUser));
        setRole({
          ...role,
          users: (role.users ?? []).filter((u) => u.id !== userRef.id),
        });
        showSuccessToast(
          t('server.entity-updated-success', { entity: t('label.role') })
        );

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      } finally {
        setIsLoadingOnSave(false);
      }
    },
    [role, t]
  );

  const handleRemoveTeam = useCallback(
    async (teamRef: EntityReference) => {
      if (!role) {
        return false;
      }

      setIsLoadingOnSave(true);
      try {
        const team = await getTeamByName(
          teamRef.fullyQualifiedName ?? teamRef.name ?? '',
          { fields: 'defaultRoles' }
        );
        const updatedDefaultRoles = (team.defaultRoles ?? []).filter(
          (r) => r.id !== role.id
        );
        const patch = compare(team, {
          ...team,
          defaultRoles: updatedDefaultRoles,
        });
        // eslint-disable-next-line openmetadata-imports/review-sequential-api-calls -- patch needs entity fetched above
        await patchTeamDetail(team.id ?? '', patch);
        setRole((prev) =>
          prev
            ? {
                ...prev,
                teams: (prev.teams ?? []).filter((t) => t.id !== teamRef.id),
              }
            : prev
        );
        showSuccessToast(
          t('server.entity-updated-success', { entity: t('label.role') })
        );

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      } finally {
        setIsLoadingOnSave(false);
      }
    },
    [role, t]
  );

  const handleAddPolicies = useCallback(
    async (policies: Policy[]) => {
      if (!role || !policies.length) {
        return;
      }
      const newRefs = policies.map(
        ({ id, name, displayName, fullyQualifiedName }) => ({
          id,
          type: EntityType.POLICY,
          name,
          displayName,
          fullyQualifiedName,
        })
      );
      const updatedRole = {
        ...role,
        policies: [...(role.policies ?? []), ...newRefs],
      };
      setIsLoadingOnSave(true);
      try {
        await patchRole(compare(role, updatedRole), role.id);
        setRole(updatedRole);
        showSuccessToast(
          t('server.entity-updated-success', { entity: t('label.role') })
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoadingOnSave(false);
      }
    },
    [role, t]
  );

  const renderTeamsTab = useCallback(
    () => (
      <EntityTable
        ariaLabel={t('label.team-plural')}
        canEditAll={Boolean(isAdminUser)}
        columns={columns}
        emptyIcon={<Teams />}
        emptyTitle={t('label.no-entity-found', {
          entity: t('label.team-plural'),
        })}
        isLoadingOnSave={isLoadingOnSave}
        items={role?.teams}
        parentName={getEntityName(role)}
        showRemove={Boolean(isAdminUser)}
        onNavigateToDetail={(item) =>
          goTo(profileHash.team(item.fullyQualifiedName ?? item.name ?? ''))
        }
        onRemove={handleRemoveTeam}
      />
    ),
    [columns, goTo, handleRemoveTeam, isAdminUser, isLoadingOnSave, role, t]
  );

  const renderUsersTab = useCallback(
    () => (
      <EntityTable
        ariaLabel={t('label.user-plural')}
        canEditAll={Boolean(isAdminUser)}
        columns={columns}
        emptyIcon={<User01 />}
        emptyTitle={t('label.no-entity-found', {
          entity: t('label.user-plural'),
        })}
        isLoadingOnSave={isLoadingOnSave}
        items={role?.users}
        parentName={getEntityName(role)}
        showRemove={Boolean(isAdminUser)}
        onNavigateToDetail={(item) =>
          goTo(profileHash.user(item.name ?? item.fullyQualifiedName ?? ''))
        }
        onRemove={handleRemoveUser}
      />
    ),
    [columns, goTo, handleRemoveUser, isAdminUser, isLoadingOnSave, role, t]
  );

  if (isLoading) {
    return <Loader />;
  }

  if (!role) {
    return null;
  }

  if (creating) {
    return (
      <AccessControlAddPolicyForm
        onCreated={async (policy) => {
          setCreating(false);
          try {
            await patchRole(
              compare(role, {
                ...role,
                policies: [
                  ...(role.policies ?? []),
                  { id: policy.id, type: EntityType.POLICY },
                ],
              }),
              role.id
            );
            await fetchRole();
            setActiveTab('rules');
          } catch (err) {
            showErrorToast(err as AxiosError);
            setActiveTab('rules');
          }
        }}
        onNavigate={() => setCreating(false)}
      />
    );
  }
  const given = recipientsLabel(role, t);
  const audience = (
    <Typography
      className="tw:min-w-0 tw:break-words tw:text-secondary"
      size="text-sm">
      {t('label.access-given')} {given}
    </Typography>
  );
  const organization = soleOrganization(role);
  const showDescription = isEditingDesc || activeTab === 'matrix';
  const renderRecipients = () => (
    <Box direction="col" gap={2}>
      <Box align="center" gap={3} justify="between" wrap="wrap">
        {audience}
        {isAdminUser && <RoleAssignment role={role} onAssigned={fetchRole} />}
      </Box>
      {organization ? (
        <Card variant="muted">
          <Box align="center" className="tw:px-4 tw:py-2" gap={3} wrap="wrap">
            <Typography className="tw:flex-1" size="text-sm" weight="medium">
              {t('label.everyone')}
            </Typography>
            <Typography className="tw:text-tertiary" size="text-sm">
              {t('label.default-role')} ·{' '}
            </Typography>
            <Button
              color="link-gray"
              size="sm"
              onPress={() =>
                goTo(
                  profileHash.team(
                    organization.fullyQualifiedName ?? 'Organization'
                  )
                )
              }>
              {getEntityName(organization)}
            </Button>
            {renderEntityCell(
              organization,
              'actions',
              Boolean(isAdminUser),
              Boolean(isAdminUser),
              isLoadingOnSave,
              handleRemoveTeam,
              { parentName: getEntityName(role) }
            )}
          </Box>
        </Card>
      ) : (
        <>
          <Typography className="tw:px-4" size="text-sm" weight="semibold">
            {getCountLabel(t('label.team-plural'), role.teams)}
          </Typography>
          {renderTeamsTab()}
          <Typography className="tw:px-4" size="text-sm" weight="semibold">
            {getCountLabel(t('label.user-plural'), role.users)}
          </Typography>
          {renderUsersTab()}
        </>
      )}
    </Box>
  );
  const policyActions = () =>
    canEditAll
      ? {
          onAdd: handleAddPolicies,
          onCreate: canAddPolicy ? () => setCreating(true) : undefined,
        }
      : {};
  const tabRenderers: Record<RoleTab, React.ReactNode> = {
    matrix: (
      <RoleAccess
        matrix
        role={role}
        onCount={setRuleCount}
        onNavigate={onNavigate}
      />
    ),
    rules: (
      <RoleAccess
        matrix={false}
        renderRemove={(item) =>
          renderEntityCell(
            item,
            'actions',
            canEditAll,
            canEditAll,
            isLoadingOnSave,
            handleRemovePolicy,
            { parentName: getEntityName(role) }
          )
        }
        role={role}
        saving={isLoadingOnSave}
        {...policyActions()}
        onCount={setRuleCount}
        onNavigate={onNavigate}
      />
    ),
    members: renderRecipients(),
  };

  const tabs = (
    <Tabs
      selectedKey={activeTab}
      onSelectionChange={(k) => setActiveTab(k as RoleTab)}>
      {/* -mb-px lays the tab underline over the row border so the divider
              also runs under the actions. */}
      <div className="tw:flex tw:items-center tw:justify-between tw:gap-4 tw:pr-4">
        <Tabs.List className="tw:-mb-px" size="sm" type="underline">
          <Tabs.Item id="matrix">{t('label.access-allows')}</Tabs.Item>
          <Tabs.Item badge={ruleCount} id="rules">
            {t('label.rule-plural')}
          </Tabs.Item>
          <Tabs.Item id="members">{t('label.access-who')}</Tabs.Item>
        </Tabs.List>
      </div>
    </Tabs>
  );

  return (
    <Box
      className="tw:px-8 tw:pb-8 tw:pt-px"
      data-testid="role-detail-container"
      direction="col"
      gap={4}>
      {tabHost ? createPortal(tabs, tabHost) : tabs}
      {activeTab !== 'members' && audience}
      {tabRenderers[activeTab]}
      {showDescription && (
        <InlineDescriptionEditor
          canEdit={canEditAll}
          description={role.description}
          editorRef={descEditorRef}
          isEditing={isEditingDesc}
          isSaving={isSavingDesc}
          t={t}
          onCancel={() => setIsEditingDesc(false)}
          onSave={handleSaveDescription}
          onStartEdit={() => setIsEditingDesc(true)}
        />
      )}
    </Box>
  );
};

export default AccessControlRoleDetail;
