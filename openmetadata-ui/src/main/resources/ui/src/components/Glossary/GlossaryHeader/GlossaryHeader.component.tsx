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
  PageHeader,
} from '@openmetadata/ui-core-components';
import { Icon as EntityStyleIcon } from '@openmetadata/ui-core-components/icon';
import {
  ChangeHierarchy02,
  ChevronDown,
  Download01,
  Edit01,
  Glossary as GlossaryIcon,
  GlossaryTerm as GlossaryTermIcon,
  ImageBrush,
  RefreshCcw01,
  Trash01,
  Upload01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { cloneDeep, isEmpty, toString } from 'lodash';
import { ReactNode, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import { ManageButtonItemLabel } from '../../../components/common/ManageButtonContentItem/ManageButtonContentItem.component';
import { useEntityExportModalProvider } from '../../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import EntityNameModal from '../../../components/Modals/EntityNameModal/EntityNameModal.component';
import { FQN_SEPARATOR_CHAR } from '../../../constants/char.constants';
import { ExportTypes } from '../../../constants/Export.constants';
import { LEARNING_PAGE_IDS } from '../../../constants/Learning.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { Operation } from '../../../generated/entity/policies/policy';
import { Style } from '../../../generated/type/tagLabel';
import { Votes } from '../../../generated/type/votes';
import {
  useDecideProposal,
  useGlossaryProposal,
} from '../../../hooks/governance/glossary/useGlossaryProposals';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useFqn } from '../../../hooks/useFqn';
import { QueryVoteType } from '../../../interface/entity/vote.interface';
import {
  exportGlossaryInCSVFormat,
  getGlossariesById,
  getGlossaryTermsById,
} from '../../../rest/glossaryAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityImportPath } from '../../../utils/EntityPureUtils';
import { getEntityVoteStatus } from '../../../utils/EntityVoteUtils';
import Fqn from '../../../utils/Fqn';
import { isAiGeneratedDraft } from '../../../utils/GlossaryPureUtils';
import { canDecideProposal } from '../../../utils/GlossaryReview/GlossaryReview.utils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { checkPermission } from '../../../utils/PermissionsUtils';
import {
  getGlossaryPath,
  getGlossaryTermsVersionsPath,
  getGlossaryVersionsPath,
} from '../../../utils/RouterUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { DomainMismatchAlert } from '../../common/DomainMismatchAlert/DomainMismatchAlert.component';
import {
  ManageMenu,
  ManageMenuItem,
  toManageMenuItems,
} from '../../common/EntityPageInfos/ManageButton/ManageMenu';
import HeaderBreadcrumb from '../../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { DEFAULT_GLOSSARY_TERM_ICON } from '../../common/IconPicker/IconPicker.constants';
import { TitleBreadcrumbProps } from '../../common/TitleBreadcrumb/TitleBreadcrumb.interface';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { StatItem } from '../../DataAssets/DataAssetsHeader/StatItem.component';
import { EntityPageTitle } from '../../Entity/EntityPageTitle/EntityPageTitle';
import { EntityStatusBadge } from '../../Entity/EntityStatusBadge/EntityStatusBadge.component';
import Voting from '../../Entity/Voting/Voting.component';
import ProposalCard from '../../governance/glossary/GlossaryReview/ProposalCard';
import GlossaryAddMenuItemLabel from '../../governance/glossary/GlossaryTermProperties/GlossaryAddMenuItemLabel';
import GlossaryTermPropertyModal from '../../governance/glossary/GlossaryTermProperties/GlossaryTermPropertyModal';
import { LearningIcon } from '../../Learning/LearningIcon/LearningIcon.component';
import ChangeParentHierarchy from '../../Modals/ChangeParentHierarchy/ChangeParentHierarchy.component';
import IconColorModal from '../../Modals/IconColorModal/IconColorModal';
import ChangeRequestsIndicator from '../../PendingChanges/ChangeRequestsIndicator.component';
import ImportOntologyModal from '../ImportOntologyModal/ImportOntologyModal.component';
import { useGlossaryStore } from '../useGlossary.store';
import { GlossaryHeaderProps } from './GlossaryHeader.interface';
import './glossery-header.less';

type TranslateFunction = ReturnType<typeof useTranslation>['t'];

const buildManageButtonContent = ({
  canEditAll,
  t,
  isGlossary,
  importExportPermissions,
  editDisplayNamePermission,
  permissions,
  handleGlossaryExportClick,
  handleGlossaryImport,
  setShowActions,
  setIsOntologyImportOpen,
  setIsNameEditing,
  setIsStyleEditing,
  setOpenChangeParentHierarchyModal,
  setIsDelete,
}: {
  t: TranslateFunction;
  isGlossary: boolean;
  importExportPermissions: boolean;
  editDisplayNamePermission: boolean;
  permissions: OperationPermission;
  /** Derived EditAll flag; the raw object is still needed for the Delete key below. */
  canEditAll: boolean;
  handleGlossaryExportClick: () => void;
  handleGlossaryImport: () => void;
  setShowActions: (value: boolean) => void;
  setIsOntologyImportOpen: (value: boolean) => void;
  setIsNameEditing: (value: boolean) => void;
  setIsStyleEditing: (value: boolean) => void;
  setOpenChangeParentHierarchyModal: (value: boolean) => void;
  setIsDelete: (value: boolean) => void;
}): ManageMenuItem[] => [
  ...(importExportPermissions
    ? (
        [
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.export-entity-help', {
                  entity: t('label.glossary-term-lowercase-plural'),
                })}
                icon={Upload01}
                id="export-button"
                name={t('label.export')}
              />
            ),
            key: 'export-button',
            onClick: (e) => {
              e.domEvent.stopPropagation();
              handleGlossaryExportClick();
              setShowActions(false);
            },
          },
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.import-entity-help', {
                  entity: t('label.glossary-term-lowercase'),
                })}
                icon={Download01}
                id="import-button"
                name={t('label.import')}
              />
            ),
            key: 'import-button',
            onClick: (e) => {
              e.domEvent.stopPropagation();
              handleGlossaryImport();
              setShowActions(false);
            },
          },
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.import-ontology-help')}
                icon={Download01}
                id="import-ontology-button"
                name={t('label.import-ontology')}
              />
            ),
            key: 'import-ontology-button',
            onClick: (e) => {
              e.domEvent.stopPropagation();
              setIsOntologyImportOpen(true);
              setShowActions(false);
            },
          },
        ] as ManageMenuItem[]
      ).filter(
        // Export and Import Ontology call glossary-only endpoints; CSV import also has a term-level page.
        ({ key }) => isGlossary || key === 'import-button'
      )
    : []),
  ...(editDisplayNamePermission
    ? ([
        {
          label: (
            <ManageButtonItemLabel
              description={t('message.rename-entity', {
                entity: isGlossary
                  ? t('label.glossary')
                  : t('label.glossary-term'),
              })}
              icon={Edit01}
              id="rename-button"
              name={t('label.rename')}
            />
          ),
          key: 'rename-button',
          onClick: (e) => {
            e.domEvent.stopPropagation();
            setIsNameEditing(true);
            setShowActions(false);
          },
        },
      ] as ManageMenuItem[])
    : []),
  ...(canEditAll && !isGlossary
    ? ([
        {
          label: (
            <ManageButtonItemLabel
              description={t('message.edit-entity-style-description', {
                entity: t('label.glossary-term'),
              })}
              icon={ImageBrush}
              id="edit-style-button"
              name={t('label.style')}
            />
          ),
          key: 'edit-style-button',
          onClick: (e) => {
            e.domEvent.stopPropagation();
            setIsStyleEditing(true);
            setShowActions(false);
          },
        },
        {
          label: (
            <ManageButtonItemLabel
              description={t('message.modify-hierarchy-entity-description', {
                entity: t('label.term'),
              })}
              icon={ChangeHierarchy02}
              id="change-parent-button"
              name={t('label.change-parent-entity', {
                entity: t('label.term'),
              })}
            />
          ),
          key: 'change-parent-button',
          onClick: (e) => {
            e.domEvent.stopPropagation();
            setOpenChangeParentHierarchyModal(true);
            setShowActions(false);
          },
        },
      ] as ManageMenuItem[])
    : []),

  ...(permissions.Delete
    ? ([
        {
          label: (
            <ManageButtonItemLabel
              description={t('message.delete-entity-type-action-description', {
                entityType: isGlossary
                  ? t('label.glossary')
                  : t('label.glossary-term'),
              })}
              icon={Trash01}
              id="delete-button"
              name={t('label.delete')}
            />
          ),
          key: 'delete-button',
          onClick: (e) => {
            e.domEvent.stopPropagation();
            setIsDelete(true);
            setShowActions(false);
          },
        },
      ] as ManageMenuItem[])
    : []),
];

const getGlossaryHeaderSuffix = (isGlossary: boolean): ReactNode =>
  !isGlossary && <LearningIcon pageId={LEARNING_PAGE_IDS.GLOSSARY_TERM} />;

interface GlossaryHeaderActionsProps {
  isVersionView?: boolean;
  createButtons: ReactNode;
  pendingChangeRequests: ReactNode;
  updateVote?: (data: {
    updatedVoteType: QueryVoteType;
  }) => void | Promise<void>;
  voteStatus: QueryVoteType;
  votes?: Votes;
  entityVersion?: number;
  version?: string;
  handleVersionClick: () => void;
  manageButtonContent: ManageMenuItem[];
  showActions: boolean;
  setShowActions: (value: boolean) => void;
  isGlossary: boolean;
  t: TranslateFunction;
}

const GlossaryHeaderActions = ({
  isVersionView,
  createButtons,
  pendingChangeRequests,
  updateVote,
  voteStatus,
  votes,
  entityVersion,
  version,
  handleVersionClick,
  manageButtonContent,
  showActions,
  setShowActions,
  isGlossary,
  t,
}: GlossaryHeaderActionsProps) => (
  <Box align="center" gap={4}>
    {!isVersionView && createButtons}

    <Box align="center" gap={4}>
      {!isVersionView && pendingChangeRequests}
      {updateVote && (
        <Voting
          voteStatus={voteStatus}
          votes={votes}
          onUpdateVote={updateVote}
        />
      )}

      {entityVersion && (
        <StatItem
          count={toString(entityVersion)}
          icon={RefreshCcw01}
          isActive={Boolean(version)}
          testId="version-button"
          tooltip={t(
            `label.${
              isVersionView ? 'exit-version-history' : 'version-plural-history'
            }`
          )}
          onClick={handleVersionClick}
        />
      )}
    </Box>

    {!isVersionView && manageButtonContent.length > 0 && (
      <ManageMenu
        isOpen={showActions}
        items={manageButtonContent}
        label={t('label.manage-entity', {
          entity: isGlossary ? t('label.glossary') : t('label.glossary-term'),
        })}
        onOpenChange={setShowActions}
      />
    )}
  </Box>
);

interface GlossaryHeaderModalsProps {
  selectedData: GlossaryTerm;
  isDelete: boolean;
  setIsDelete: (value: boolean) => void;
  handleDelete: () => Promise<void>;
  isNameEditing: boolean;
  setIsNameEditing: (value: boolean) => void;
  onNameSave: (obj: { name: string; displayName?: string }) => Promise<void>;
  isStyleEditing: boolean;
  setIsStyleEditing: (value: boolean) => void;
  onStyleSave: (data: Style) => Promise<void>;
  openChangeParentHierarchyModal: boolean;
  setOpenChangeParentHierarchyModal: (value: boolean) => void;
  isOntologyImportOpen: boolean;
  setIsOntologyImportOpen: (value: boolean) => void;
  refreshGlossaryTerms: () => void;
  t: TranslateFunction;
}

const GlossaryHeaderModals = ({
  selectedData,
  isDelete,
  setIsDelete,
  handleDelete,
  isNameEditing,
  setIsNameEditing,
  onNameSave,
  isStyleEditing,
  setIsStyleEditing,
  onStyleSave,
  openChangeParentHierarchyModal,
  setOpenChangeParentHierarchyModal,
  isOntologyImportOpen,
  setIsOntologyImportOpen,
  refreshGlossaryTerms,
  t,
}: GlossaryHeaderModalsProps) => (
  <>
    {selectedData && (
      <DeleteModal
        entityTitle={selectedData.name}
        message={t('message.delete-entity-message', {
          entity: selectedData.name,
        })}
        open={isDelete}
        onCancel={() => setIsDelete(false)}
        onDelete={handleDelete}
      />
    )}

    <EntityNameModal<GlossaryTerm>
      allowRename
      entity={selectedData}
      nameValidationRules={[
        {
          min: 1,
          max: 128,
          message: t('message.entity-size-in-between', {
            entity: t('label.name'),
            min: 1,
            max: 128,
          }),
        },
      ]}
      title={t('label.edit-entity', {
        entity: t('label.name'),
      })}
      visible={isNameEditing}
      onCancel={() => setIsNameEditing(false)}
      onSave={onNameSave}
    />

    <IconColorModal
      defaultIcon={DEFAULT_GLOSSARY_TERM_ICON}
      open={isStyleEditing}
      style={selectedData.style}
      onCancel={() => setIsStyleEditing(false)}
      onSubmit={onStyleSave}
    />

    {openChangeParentHierarchyModal && (
      <ChangeParentHierarchy
        selectedData={selectedData}
        onCancel={() => setOpenChangeParentHierarchyModal(false)}
      />
    )}

    {isOntologyImportOpen && (
      <ImportOntologyModal
        glossaryName={selectedData.fullyQualifiedName ?? ''}
        open={isOntologyImportOpen}
        onCancel={() => setIsOntologyImportOpen(false)}
        onSuccess={refreshGlossaryTerms}
      />
    )}
  </>
);

interface GlossaryTermAiDraftNoticeProps {
  term: GlossaryTerm;
  isGlossary: boolean;
  isVersionView?: boolean;
  onDecided?: () => void;
}

/** An AI agent's proposal heads its term's page, decided there through its approval request. */
const GlossaryTermAiDraftNotice = ({
  term,
  isGlossary,
  isVersionView,
  onDecided,
}: GlossaryTermAiDraftNoticeProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const isAiProposal =
    !isGlossary && !isVersionView && isAiGeneratedDraft(term);
  const proposal = useGlossaryProposal(isAiProposal ? term.id : undefined);
  const decide = useDecideProposal();

  // Until its approval request loads, the card could not say who decides the proposal.
  if (!isAiProposal || !proposal) {
    return null;
  }

  return (
    <div className="tw:mb-3" data-testid="ai-generated-term-card">
      <ProposalCard
        canDecide={!term.deleted && canDecideProposal(proposal, currentUser)}
        proposal={proposal}
        onDecide={async (decision, comment) => {
          if (await decide(proposal, decision, comment)) {
            onDecided?.();
          } else {
            showSuccessToast(t('message.vote-recorded'));
          }
        }}
      />
    </div>
  );
};

const GlossaryHeader = ({
  onDelete,
  onAssetAdd,
  onAddGlossaryTerm,
  onProposalDecided,
  updateVote,
}: GlossaryHeaderProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { fqn } = useFqn();
  const { currentUser } = useApplicationStore();
  const isAiMode = useIsAiMode();
  const {
    onUpdate,
    data: selectedData,
    isVersionView,
    permissions,
    type: entityType,
  } = useGenericContext<GlossaryTerm>();

  const { version, id } = useRequiredParams<{
    version: string;
    id: string;
  }>();
  const { showModal } = useEntityExportModalProvider();
  const [breadcrumb, setBreadcrumb] = useState<
    TitleBreadcrumbProps['titleLinks']
  >([]);
  const [showActions, setShowActions] = useState(false);
  const [isDelete, setIsDelete] = useState<boolean>(false);
  const [isNameEditing, setIsNameEditing] = useState<boolean>(false);
  const [latestGlossaryData, setLatestGlossaryData] = useState<
    Glossary | GlossaryTerm
  >();
  const [isStyleEditing, setIsStyleEditing] = useState(false);
  const [openChangeParentHierarchyModal, setOpenChangeParentHierarchyModal] =
    useState(false);
  const [isOntologyImportOpen, setIsOntologyImportOpen] = useState(false);
  const [isAddPropertyOpen, setIsAddPropertyOpen] = useState(false);
  const isGlossary = entityType === EntityType.GLOSSARY;
  const { permissions: globalPermissions } = usePermissionProvider();
  const { refreshGlossaryTerms } = useGlossaryStore();

  const createGlossaryTermPermission = useMemo(
    () =>
      checkPermission(
        Operation.Create,
        ResourceEntity.GLOSSARY_TERM,
        globalPermissions
      ),
    [globalPermissions]
  );

  const importExportPermissions = useMemo(
    () =>
      checkPermission(
        Operation.All,
        ResourceEntity.GLOSSARY_TERM,
        globalPermissions
      ) ||
      checkPermission(
        Operation.EditAll,
        ResourceEntity.GLOSSARY_TERM,
        globalPermissions
      ) ||
      permissions[Operation.All] ||
      permissions[Operation.EditAll],
    [globalPermissions, permissions]
  );

  // To fetch the latest glossary data
  // necessary to handle back click functionality to work properly in version page
  const fetchCurrentGlossaryInfo = async () => {
    try {
      const res = isGlossary
        ? await getGlossariesById(id)
        : await getGlossaryTermsById(id);

      setLatestGlossaryData(res);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const glossaryTermStatus: EntityStatus | null = useMemo(() => {
    if (!isGlossary) {
      return selectedData.entityStatus ?? EntityStatus.Approved;
    }

    return null;
  }, [isGlossary, selectedData]);

  // Consumer via useGenericContext(). No `deleted` argument: neither call site here
  // (editDisplayNamePermission, the style/change-parent menu items below) ever
  // referenced selectedData.deleted in the old code, so getDerivedPermissionFlags
  // defaults to its `deleted = false` — nothing to gate. Status-based gating
  // (glossaryTermStatus / EntityStatus.Approved, used for createButtons) is a
  // separate, unrelated concept and is left untouched per the batch's guidance not to
  // fold status logic into permission flags.
  const { canEditAll, canEditDisplayName } = useMemo(
    () => getDerivedPermissionFlags(permissions),
    [permissions]
  );
  const { canCreateProperty, canEditPropertyValues } = useMemo(
    () => getDerivedPermissionFlags(permissions, selectedData.deleted),
    [permissions, selectedData.deleted]
  );

  const voteStatus = useMemo(
    () => getEntityVoteStatus(currentUser?.id ?? '', selectedData.votes),
    [selectedData.votes, currentUser]
  );

  const icon = useMemo(
    () => (
      <FeaturedIcon
        color="gray"
        icon={
          isGlossary ? (
            GlossaryIcon
          ) : (
            <EntityStyleIcon
              fallback={<GlossaryTermIcon size={20} />}
              iconValue={selectedData.style?.iconURL}
              size={20}
            />
          )
        }
        size="md"
        theme="surface"
      />
    ),
    [selectedData, isGlossary]
  );

  const handleAddGlossaryTermClick = useCallback(() => {
    onAddGlossaryTerm(!isGlossary ? selectedData : undefined);
  }, [fqn]);

  const handleGlossaryImport = () =>
    navigate(
      getEntityImportPath(
        isGlossary ? EntityType.GLOSSARY : EntityType.GLOSSARY_TERM,
        fqn
      )
    );

  const handleVersionClick = async () => {
    let path: string;
    if (isVersionView) {
      path = getGlossaryPath(latestGlossaryData?.fullyQualifiedName);
    } else {
      path = isGlossary
        ? getGlossaryVersionsPath(
            selectedData.id,
            toString(selectedData.version)
          )
        : getGlossaryTermsVersionsPath(
            selectedData.id,
            toString(selectedData.version)
          );
    }

    navigate(path);
  };

  const handleDelete = async () => {
    const { id } = selectedData;
    await onDelete(id);
    setIsDelete(false);
  };

  const onNameSave = async (obj: { name: string; displayName?: string }) => {
    const { name, displayName } = obj;
    let updatedDetails = cloneDeep(selectedData);

    updatedDetails = {
      ...selectedData,
      name: name?.trim() || selectedData.name,
      displayName: displayName?.trim(),
    };

    await onUpdate(updatedDetails);
    setIsNameEditing(false);
  };

  const onStyleSave = async (data: Style) => {
    const style: Style = {
      // if color/iconURL is empty or undefined send undefined
      color: !isEmpty(data.color) ? data.color : undefined,
      iconURL: !isEmpty(data.iconURL) ? data.iconURL : undefined,
    };
    const updatedDetails = {
      ...selectedData,
      style,
    };

    await onUpdate(updatedDetails);
    setIsStyleEditing(false);
  };

  const addButtonContent = [
    {
      label: (
        <GlossaryAddMenuItemLabel
          description={t('message.child-term-inherits-properties')}
          name={t('label.child-term')}
        />
      ),
      key: '1',
      onClick: handleAddGlossaryTermClick,
    },
    ...(canCreateProperty
      ? [
          {
            label: (
              <GlossaryAddMenuItemLabel
                description={t('message.define-property-on-this-term')}
                name={t('label.property')}
              />
            ),
            key: '3',
            onClick: () => setIsAddPropertyOpen(true),
          },
        ]
      : []),
    {
      label: t('label.asset-plural'),
      key: '2',
      onClick: onAssetAdd,
    },
  ];

  const handleGlossaryExportClick = useCallback(async () => {
    if (selectedData) {
      showModal({
        name: selectedData?.fullyQualifiedName || '',
        onExport: exportGlossaryInCSVFormat,
        exportTypes: [ExportTypes.CSV],
      });
    }
  }, [selectedData]);

  const manageButtonContent: ManageMenuItem[] = buildManageButtonContent({
    t,
    isGlossary,
    importExportPermissions,
    editDisplayNamePermission: canEditDisplayName,
    permissions,
    canEditAll,
    handleGlossaryExportClick,
    handleGlossaryImport,
    setShowActions,
    setIsOntologyImportOpen,
    setIsNameEditing,
    setIsStyleEditing,
    setOpenChangeParentHierarchyModal,
    setIsDelete,
  });

  const statusBadge = useMemo(() => {
    const entityStatus = selectedData.entityStatus ?? EntityStatus.Approved;

    return (
      <EntityStatusBadge
        entityId={selectedData.id}
        entityType={isGlossary ? EntityType.GLOSSARY : EntityType.GLOSSARY_TERM}
        fqn={selectedData.fullyQualifiedName}
        showDivider={false}
        status={entityStatus}
      />
    );
  }, [selectedData, isGlossary]);

  const createButtons = useMemo(() => {
    if (permissions.Create || createGlossaryTermPermission) {
      return isGlossary ? (
        <Button
          color="primary"
          data-testid="add-new-tag-button-header"
          size="sm"
          onPress={handleAddGlossaryTermClick}>
          {t('label.add-entity', { entity: t('label.term-lowercase') })}
        </Button>
      ) : (
        <>
          {glossaryTermStatus &&
            glossaryTermStatus === EntityStatus.Approved && (
              <ManageMenu
                items={toManageMenuItems(addButtonContent)}
                label={t('label.add')}
                menuTestId="glossary-term-add-menu"
                trigger={
                  <Button
                    color="primary"
                    data-testid="glossary-term-add-button-menu"
                    iconTrailing={ChevronDown}
                    size="sm">
                    {t('label.add')}
                  </Button>
                }
              />
            )}
        </>
      );
    }

    return null;
  }, [
    isGlossary,
    permissions,
    createGlossaryTermPermission,
    addButtonContent,
    glossaryTermStatus,
  ]);

  /**
   * To create breadcrumb from the fqn
   * @param fqn fqn of glossary or glossary term
   */
  const handleBreadcrumb = (fqn: string) => {
    if (!fqn) {
      return;
    }

    const arr = !isGlossary ? Fqn.split(fqn) : [];
    const dataFQN: Array<string> = [];
    const newData = [
      {
        name: t('label.glossary-plural'),
        url: getGlossaryPath(arr[0]),
        activeTitle: false,
      },
      ...arr.slice(0, -1).map((d) => {
        dataFQN.push(d);

        return {
          name: d,
          url: getGlossaryPath(dataFQN.join(FQN_SEPARATOR_CHAR)),
          activeTitle: false,
        };
      }),
    ];

    setBreadcrumb(newData);
  };

  useEffect(() => {
    const { fullyQualifiedName, name } = selectedData;
    handleBreadcrumb(fullyQualifiedName ?? name);
  }, [selectedData]);

  // Same shape DataAssetsHeader hands HeaderBreadcrumb: ancestors link, the
  // current entity closes the trail unlinked.
  const breadcrumbItems = useMemo(
    () => [
      ...breadcrumb.map((link) => ({
        label: link.name,
        href: link.url ? String(link.url) : undefined,
      })),
      { label: getEntityName(selectedData) },
    ],
    [breadcrumb, selectedData]
  );

  useEffect(() => {
    if (isVersionView) {
      fetchCurrentGlossaryInfo();
    }
  }, [id]);

  // Same placement as ContextCenterHeader: classic mode shows the trail (with
  // Home) above the card, AI mode tucks it inside the card without Home.
  const breadcrumbEl = (
    <HeaderBreadcrumb
      autoCollapse
      noMargin
      items={breadcrumbItems}
      showHome={!isAiMode}
    />
  );

  return (
    <>
      {!isAiMode && <div className="tw:mb-3">{breadcrumbEl}</div>}
      {isAddPropertyOpen && (
        <GlossaryTermPropertyModal
          canEditValues={canEditPropertyValues}
          mode="new"
          owner={selectedData}
          ownerType={isGlossary ? 'glossary' : 'glossaryTerm'}
          onClose={() => setIsAddPropertyOpen(false)}
        />
      )}
      {!isVersionView && selectedData && (
        <DomainMismatchAlert
          className="tw:mb-3"
          domains={selectedData.domains}
          entityId={selectedData.id}
        />
      )}
      <GlossaryTermAiDraftNotice
        isGlossary={isGlossary}
        isVersionView={isVersionView}
        term={selectedData}
        onDecided={onProposalDecided}
      />
      <PageHeader
        actions={
          <GlossaryHeaderActions
            createButtons={createButtons}
            entityVersion={selectedData?.version}
            handleVersionClick={handleVersionClick}
            isGlossary={isGlossary}
            isVersionView={isVersionView}
            manageButtonContent={manageButtonContent}
            pendingChangeRequests={
              <ChangeRequestsIndicator
                entityId={selectedData?.id ?? ''}
                entityType={
                  isGlossary ? EntityType.GLOSSARY : EntityType.GLOSSARY_TERM
                }
              />
            }
            setShowActions={setShowActions}
            showActions={showActions}
            t={t}
            updateVote={updateVote}
            version={version}
            voteStatus={voteStatus}
            votes={selectedData.votes}
          />
        }
        breadcrumb={isAiMode ? breadcrumbEl : undefined}
        className="glossary-header"
        data-testid="glossary-header"
        title={
          <EntityPageTitle
            actions={getGlossaryHeaderSuffix(isGlossary)}
            badges={statusBadge}
            deleted={selectedData.deleted}
            displayName={selectedData.displayName}
            icon={icon}
            name={selectedData.name}
          />
        }
      />
      <GlossaryHeaderModals
        handleDelete={handleDelete}
        isDelete={isDelete}
        isNameEditing={isNameEditing}
        isOntologyImportOpen={isOntologyImportOpen}
        isStyleEditing={isStyleEditing}
        openChangeParentHierarchyModal={openChangeParentHierarchyModal}
        refreshGlossaryTerms={refreshGlossaryTerms}
        selectedData={selectedData}
        setIsDelete={setIsDelete}
        setIsNameEditing={setIsNameEditing}
        setIsOntologyImportOpen={setIsOntologyImportOpen}
        setIsStyleEditing={setIsStyleEditing}
        setOpenChangeParentHierarchyModal={setOpenChangeParentHierarchyModal}
        t={t}
        onNameSave={onNameSave}
        onStyleSave={onStyleSave}
      />
    </>
  );
};

export default GlossaryHeader;
