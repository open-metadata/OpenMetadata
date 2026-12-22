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
  Badge,
  Box,
  Button,
  ButtonUtility,
  FeaturedIcon,
  Owner,
  PageHeader,
  Tooltip,
} from '@openmetadata/ui-core-components';
import {
  Classification as ClassificationIcon,
  Download01,
  Edit01,
  Lock01,
  Plus,
  RefreshCcw01,
  Tag01,
  Upload01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { capitalize, isEmpty, isUndefined, toString } from 'lodash';
import {
  forwardRef,
  ReactNode,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../../constants/constants';
import { CustomizeEntityType } from '../../../constants/Customize.constants';
import { ExportTypes } from '../../../constants/Export.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import {
  OperationPermission,
  UIPermission,
} from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Classification } from '../../../generated/entity/classification/classification';
import { Tag } from '../../../generated/entity/classification/tag';
import { Operation } from '../../../generated/entity/policies/policy';
import { EntityReference } from '../../../generated/entity/type';
import { Paging } from '../../../generated/type/paging';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useEntityRules } from '../../../hooks/useEntityRules';
import { useFqn } from '../../../hooks/useFqn';
import { exportClassificationInCSVFormat, getTags } from '../../../rest/tagAPI';
import { getClassificationInfo } from '../../../utils/ClassificationPureUtils';
import {
  getClassificationExtraDropdownContent,
  getTagsTableColumn,
} from '../../../utils/ClassificationUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityImportPath } from '../../../utils/EntityPureUtils';
import {
  DerivedPermissionFlags,
  getDerivedPermissionFlags,
} from '../../../utils/PermissionDerivation';
import { checkPermission } from '../../../utils/PermissionsUtils';
import {
  getClassificationDetailsPath,
  getClassificationVersionsPath,
} from '../../../utils/RouterUtils';
import { getErrorText } from '../../../utils/StringUtils';
import tagClassBase from '../../../utils/TagClassBase';
import { showErrorToast } from '../../../utils/ToastUtils';
import AppBadge from '../../common/Badge/Badge.component';
import { DomainLabel } from '../../common/DomainLabel/DomainLabel.component';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Description from '../../common/EntityDescription/Description';
import ManageButton from '../../common/EntityPageInfos/ManageButton/ManageButton';
import HeaderBreadcrumb from '../../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import Loader from '../../common/Loader/Loader';
import { ManageButtonItemLabel } from '../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import { NextPreviousProps } from '../../common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import { UserTeamSelectableList } from '../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import WidgetCard from '../../common/WidgetCard/WidgetCard';
import { GenericProvider } from '../../Customization/GenericProvider/GenericProvider';
import { StatItem } from '../../DataAssets/DataAssetsHeader/StatItem.component';
import { useEntityExportModalProvider } from '../../Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { EntityPageTitle } from '../../Entity/EntityPageTitle/EntityPageTitle';
import './classification-details.less';
import { ClassificationDetailsProps } from './ClassificationDetails.interface';
import { useTagUsageCounts } from './useTagUsageCounts';

function computeEditDescriptionPermission(
  isVersionView: boolean,
  isClassificationDisabled: boolean,
  flags: DerivedPermissionFlags
): boolean {
  // explicit-deny-wins (Task 6 Finding 1): the raw `EditAll || EditDescription` let a
  // classification-level EditAll override an explicit `EditDescription: false`.
  return (
    !isVersionView && !isClassificationDisabled && flags.canEditDescription
  );
}

function computeCreatePermission(
  isVersionView: boolean,
  permissions: UIPermission,
  flags: DerivedPermissionFlags
): boolean {
  return (
    !isVersionView &&
    (checkPermission(Operation.Create, ResourceEntity.TAG, permissions) ||
      flags.canEditAll)
  );
}

function computeEditOwnerPermission(
  isEditable: boolean,
  flags: DerivedPermissionFlags
): boolean {
  // explicit-deny-wins, same as computeEditDescriptionPermission above.
  return isEditable && flags.canEditOwners;
}

function computeClassificationPermissionFlags(
  permissions: UIPermission,
  classificationPermissions: OperationPermission,
  flags: DerivedPermissionFlags,
  isVersionView: boolean,
  isClassificationDisabled: boolean,
  isSystemClassification: boolean,
  isClassificationDeleted: boolean
) {
  const isEditable = !isClassificationDisabled && !isClassificationDeleted;

  return {
    editClassificationPermission: flags.canEditAll,
    editDescriptionPermission: computeEditDescriptionPermission(
      isVersionView,
      isClassificationDisabled,
      flags
    ),
    createPermission: computeCreatePermission(
      isVersionView,
      permissions,
      flags
    ),
    deletePermission:
      classificationPermissions.Delete && !isSystemClassification,
    editOwnerPermission: computeEditOwnerPermission(isEditable, flags),
    editDomainPermission: isEditable && flags.canEditDomains,
  };
}

const ClassificationDetails = forwardRef(
  (
    {
      currentClassification,
      handleAfterDeleteAction,
      classificationPermissions,
      handleUpdateClassification,
      handleClassificationDomainsUpdate,
      handleEditTagClick,
      deleteTags,
      isAddingTag,
      handleActionDeleteTag,
      handleAddNewTagClick,
      disableEditButton,
      isVersionView = false,
      isClassificationLoading = false,
      handleToggleDisable,
      handleEditClassificationClick,
    }: Readonly<ClassificationDetailsProps>,
    ref
  ) => {
    const { theme } = useApplicationStore();
    const { permissions } = usePermissionProvider();
    const { showModal } = useEntityExportModalProvider();
    const { t } = useTranslation();
    const isAiMode = useIsAiMode();
    const { fqn: tagCategoryName } = useFqn();
    const navigate = useNavigate();
    const { entityRules } = useEntityRules(EntityType.CLASSIFICATION);
    const [tags, setTags] = useState<Tag[]>([]);
    const [isTagsLoading, setIsTagsLoading] = useState(true);
    const isLoading = isTagsLoading || isClassificationLoading;
    const previousClassificationRef = useRef<string | undefined>();
    // Set where the paging is reset to page 1 and that page is fetched directly, so the paging
    // effect skips the duplicate fetch the URL change triggers.
    const skipNextPagingFetchRef = useRef(false);
    const tagsRequestIdRef = useRef(0);
    const {
      currentPage,
      paging,
      pageSize,
      pagingCursor,
      handlePageChange,
      handlePageSizeChange,
      handlePagingChange,
      showPagination,
    } = usePaging();

    // The version view has no usage column to fill
    const { usageCounts, isUsageCountsLoading } = useTagUsageCounts(
      currentClassification?.fullyQualifiedName,
      tags,
      !isVersionView
    );

    const fetchClassificationChildren = async (
      currentClassificationName: string,
      paging?: Partial<Paging>
    ) => {
      // A refresh can still be in flight when the user switches classification or pages on:
      // only the latest request may write the rows, the paging, the URL and the loading state.
      tagsRequestIdRef.current += 1;
      const requestId = tagsRequestIdRef.current;
      const isLatestRequest = () => requestId === tagsRequestIdRef.current;
      setIsTagsLoading(true);
      setTags([]);
      try {
        const { data, paging: tagPaging } = await getTags({
          fields: `${TabSpecificField.OWNERS},${TabSpecificField.DOMAINS}`,
          parent: currentClassificationName,
          after: paging?.after,
          before: paging?.before,
          limit: pageSize,
        });
        if (!isLatestRequest()) {
          return;
        }
        if (isEmpty(data) && (paging?.after || paging?.before)) {
          // A later page can empty (its last tag deleted, or a stale URL). With no rows the panel
          // shows the empty-classification placeholder instead of the table and its pager. Go to
          // page 1, not the previous page: the server rejects the `before` cursor an empty page
          // returns ("Invalid pagination cursor"). The page-1 request owns the loading state.
          skipNextPagingFetchRef.current = true;
          handlePageChange(1, { cursorType: null, cursorValue: undefined });
          fetchClassificationChildren(currentClassificationName);
        } else {
          setTags(data);
          handlePagingChange(tagPaging);
        }
      } catch (error) {
        if (isLatestRequest()) {
          const errMsg = getErrorText(
            error as AxiosError,
            t('server.entity-fetch-error', { entity: t('label.tag-plural') })
          );
          showErrorToast(errMsg);
          setTags([]);
        }
      } finally {
        if (isLatestRequest()) {
          setIsTagsLoading(false);
        }
      }
    };

    const fetchCurrentPageTags = (currentClassificationName: string) => {
      const { cursorType, cursorValue } = pagingCursor ?? {};

      fetchClassificationChildren(
        currentClassificationName,
        cursorType && cursorValue ? { [cursorType]: cursorValue } : undefined
      );
    };

    const handleTagsPageChange: NextPreviousProps['pagingHandler'] = ({
      currentPage,
      cursorType,
    }) => {
      if (cursorType) {
        handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pageSize
        );
      }
    };

    const {
      currentVersion,
      isClassificationDisabled,
      name,
      displayName,
      description,
      isTier,
      isSystemClassification,
      isClassificationDeleted,
    } = useMemo(
      () => getClassificationInfo(currentClassification, isVersionView),
      [currentClassification, isVersionView]
    );

    const versionHandler = useCallback(() => {
      if (isVersionView) {
        navigate(getClassificationDetailsPath(tagCategoryName));
      } else {
        navigate(
          getClassificationVersionsPath(
            tagCategoryName,
            toString(currentVersion)
          )
        );
      }
    }, [currentVersion, tagCategoryName]);

    // Prop stays raw (OperationPermission) — ClassificationUtils.tsx's getTagsTableColumn
    // (out of this batch's scope: src/utils/**, not src/components/**) also consumes this
    // object verbatim, and the GenericProvider context below exposes it to consumers as-is
    // (TableProfilerProvider precedent, Task 8 Batch 3). No `deleted` argument:
    // isClassificationDeleted is a separate, already-computed local (from
    // getClassificationInfo) folded into `isEditable` below, never passed into the
    // derivation itself — the old expressions never gated on it either.
    const classificationFlags = useMemo(
      () => getDerivedPermissionFlags(classificationPermissions),
      [classificationPermissions]
    );

    const {
      editClassificationPermission,
      editDescriptionPermission,
      createPermission,
      deletePermission,
      editOwnerPermission,
      editDomainPermission,
    } = useMemo(
      () =>
        computeClassificationPermissionFlags(
          permissions,
          classificationPermissions,
          classificationFlags,
          isVersionView,
          isClassificationDisabled,
          isSystemClassification,
          isClassificationDeleted
        ),
      [
        permissions,
        classificationPermissions,
        classificationFlags,
        isVersionView,
        isClassificationDisabled,
        isSystemClassification,
        isClassificationDeleted,
      ]
    );

    const headerBadge = useMemo(
      () =>
        isSystemClassification ? (
          <AppBadge
            className="whitespace-nowrap"
            icon={<Lock01 size={12} />}
            label={capitalize(currentClassification?.provider)}
          />
        ) : null,
      [isSystemClassification, currentClassification]
    );

    const showDisableOption = useMemo(
      () => !isTier && isSystemClassification && editClassificationPermission,
      [isTier, isSystemClassification, editClassificationPermission]
    );

    // The edit drawer edits every classification field, so it needs full
    // EditAll access.
    const showEditOption = useMemo(
      () =>
        !isVersionView &&
        !isClassificationDisabled &&
        editClassificationPermission,
      [isVersionView, isClassificationDisabled, editClassificationPermission]
    );

    // Import/export are not offered for system-generated classifications
    // (e.g. Tier, Certification), whose tags are managed by the platform.
    const showExportOption = useMemo(
      () =>
        !isVersionView &&
        !isSystemClassification &&
        classificationFlags.canViewAll,
      [isVersionView, isSystemClassification, classificationFlags]
    );

    // Import creates/updates tags, so it needs full EditAll access and is not
    // available in version view, on a disabled classification, or on a
    // system-generated classification.
    const showImportOption = useMemo(
      () =>
        !isVersionView &&
        !isClassificationDisabled &&
        !isSystemClassification &&
        classificationFlags.canEditAll,
      [
        isVersionView,
        isClassificationDisabled,
        isSystemClassification,
        classificationFlags,
      ]
    );

    const showManageButton = useMemo(() => {
      const hasEditOrDeleteAccess =
        showEditOption || deletePermission || showDisableOption;
      const hasImportExportAccess = showExportOption || showImportOption;

      return !isVersionView && (hasEditOrDeleteAccess || hasImportExportAccess);
    }, [
      showEditOption,
      deletePermission,
      showDisableOption,
      showExportOption,
      showImportOption,
      isVersionView,
    ]);

    const handleClassificationExportClick = useCallback(() => {
      if (currentClassification?.fullyQualifiedName) {
        showModal({
          name: currentClassification.fullyQualifiedName,
          onExport: exportClassificationInCSVFormat,
          exportTypes: [ExportTypes.CSV],
        });
      }
    }, [currentClassification, showModal]);

    const handleClassificationImportClick = useCallback(() => {
      if (currentClassification?.fullyQualifiedName) {
        navigate(
          getEntityImportPath(
            EntityType.CLASSIFICATION,
            currentClassification.fullyQualifiedName
          )
        );
      }
    }, [currentClassification, navigate]);

    const handleUpdateDescription = async (updatedHTML: string) => {
      if (!isUndefined(currentClassification)) {
        handleUpdateClassification?.({
          ...currentClassification,
          description: updatedHTML,
        });
      }
    };

    const handleEnableDisableClassificationClick = useCallback(() => {
      if (!isUndefined(currentClassification)) {
        handleUpdateClassification?.({
          ...currentClassification,
          disabled: !isClassificationDisabled,
        });
      }
    }, [
      currentClassification,
      handleUpdateClassification,
      isClassificationDisabled,
    ]);

    const addTagButtonToolTip = useMemo(() => {
      if (isClassificationDisabled) {
        return t('message.disabled-classification-actions-message');
      }
      if (!createPermission) {
        return t('message.no-permission-for-action');
      }

      return null;
    }, [createPermission, isClassificationDisabled]);

    const tableColumn: ColumnsType<Tag> = useMemo(
      () =>
        getTagsTableColumn({
          isClassificationDisabled,
          classificationPermissions,
          deleteTags,
          disableEditButton,
          handleEditTagClick,
          handleActionDeleteTag,
          isVersionView,
          handleToggleDisable,
          usageCounts,
          isUsageCountsLoading,
        }),
      [
        isClassificationDisabled,
        classificationPermissions,
        deleteTags,
        disableEditButton,
        handleEditTagClick,
        handleActionDeleteTag,
        isVersionView,
        handleToggleDisable,
        usageCounts,
        isUsageCountsLoading,
      ]
    );

    const extraDropdownContent = useMemo(
      () => [
        ...getClassificationExtraDropdownContent(
          showDisableOption,
          isClassificationDisabled,
          handleEnableDisableClassificationClick,
          showEditOption,
          handleEditClassificationClick
        ),
        ...(showImportOption
          ? [
              {
                label: (
                  <ManageButtonItemLabel
                    description={t('message.import-entity-help', {
                      entity: t('label.tag-lowercase-plural'),
                    })}
                    icon={Download01}
                    id="import-button"
                    name={t('label.import')}
                  />
                ),
                key: 'import-button',
                onClick: handleClassificationImportClick,
              },
            ]
          : []),
        ...(showExportOption
          ? [
              {
                label: (
                  <ManageButtonItemLabel
                    description={t('message.export-entity-help', {
                      entity: t('label.tag-lowercase-plural'),
                    })}
                    icon={Upload01}
                    id="export-button"
                    name={t('label.export')}
                  />
                ),
                key: 'export-button',
                onClick: handleClassificationExportClick,
              },
            ]
          : []),
      ],
      [
        isClassificationDisabled,
        showDisableOption,
        handleEnableDisableClassificationClick,
        showEditOption,
        handleEditClassificationClick,
        showImportOption,
        handleClassificationImportClick,
        showExportOption,
        handleClassificationExportClick,
      ]
    );

    const isPagedPastFirstPage =
      Number(pagingCursor.currentPage) !== 1 ||
      Boolean(pagingCursor.cursorType || pagingCursor.cursorValue);

    useEffect(() => {
      if (currentClassification?.fullyQualifiedName && !isAddingTag) {
        const classificationChanged =
          previousClassificationRef.current !== undefined &&
          previousClassificationRef.current !==
            currentClassification.fullyQualifiedName;

        previousClassificationRef.current =
          currentClassification.fullyQualifiedName;

        if (classificationChanged) {
          skipNextPagingFetchRef.current = isPagedPastFirstPage;
          handlePageChange(1, { cursorType: null, cursorValue: undefined });
          fetchClassificationChildren(currentClassification.fullyQualifiedName);

          return;
        }

        if (skipNextPagingFetchRef.current) {
          skipNextPagingFetchRef.current = false;

          // Only page 1 was fetched directly. A flag whose reset never reached this effect (it
          // returns early while a tag is being added) must not swallow a later page's fetch.
          if (!isPagedPastFirstPage) {
            return;
          }
        }

        fetchCurrentPageTags(currentClassification.fullyQualifiedName);
      }
    }, [currentClassification?.fullyQualifiedName, pageSize, pagingCursor]);

    useImperativeHandle(ref, () => ({
      refreshClassificationTags() {
        if (currentClassification?.fullyQualifiedName) {
          fetchCurrentPageTags(currentClassification.fullyQualifiedName);
        }
      },
    }));

    function renderHeaderCard(
      classification: Classification,
      breadcrumb?: ReactNode
    ) {
      const headerName = name ?? classification.name;

      return (
        <PageHeader
          actions={
            <Box align="center" gap={4}>
              {createPermission && (
                <Tooltip
                  isDisabled={!addTagButtonToolTip}
                  title={addTagButtonToolTip ?? ''}>
                  <Button
                    color="primary"
                    data-testid="add-new-tag-button"
                    isDisabled={isClassificationDisabled}
                    size="sm"
                    onPress={handleAddNewTagClick}>
                    {t('label.add-entity', {
                      entity: t('label.tag'),
                    })}
                  </Button>
                </Tooltip>
              )}

              <StatItem
                count={currentVersion}
                icon={RefreshCcw01}
                testId="version-button"
                tooltip={t(
                  `label.${
                    isVersionView
                      ? 'exit-version-history'
                      : 'version-plural-history'
                  }`
                )}
                onClick={versionHandler}
              />

              {showManageButton && (
                <ManageButton
                  isRecursiveDelete
                  afterDeleteAction={handleAfterDeleteAction}
                  allowSoftDelete={false}
                  canDelete={deletePermission && !isClassificationDisabled}
                  displayName={getEntityName(classification)}
                  entityFQN={classification.fullyQualifiedName}
                  entityId={classification.id}
                  entityName={classification.name}
                  entityType={EntityType.CLASSIFICATION}
                  extraDropdownContent={extraDropdownContent}
                />
              )}
            </Box>
          }
          breadcrumb={breadcrumb}
          data-testid="header"
          title={
            <EntityPageTitle
              badges={
                <>
                  {isClassificationDisabled && (
                    <Badge
                      color="gray"
                      data-testid="disabled"
                      size="sm"
                      type="pill-color">
                      {t('label.disabled')}
                    </Badge>
                  )}
                  {headerBadge}
                  {classification.mutuallyExclusive && (
                    <Box data-testid="mutually-exclusive-container">
                      <AppBadge
                        bgColor={theme.primaryColor}
                        className="whitespace-nowrap"
                        label={t('label.mutually-exclusive')}
                      />
                    </Box>
                  )}
                </>
              }
              displayName={displayName}
              icon={
                <FeaturedIcon
                  color="gray"
                  icon={ClassificationIcon}
                  size="md"
                  theme="surface"
                />
              }
              name={headerName}
              testId={`classification-${headerName}`}
            />
          }
          variant={isAiMode ? 'gradient' : 'flat'}
        />
      );
    }

    function renderHeaderRow() {
      if (!currentClassification) {
        return null;
      }

      // Same placement as ContextCenterHeader: classic mode shows the trail (with
      // Home) above the card, AI mode tucks it inside the card without Home.
      const breadcrumbEl = (
        <HeaderBreadcrumb
          autoCollapse
          noMargin
          items={[
            {
              label: t('label.classification-plural'),
              href: ROUTES.TAGS,
            },
            { label: getEntityName(currentClassification) },
          ]}
          showHome={!isAiMode}
        />
      );

      return (
        <>
          {!isAiMode && <div className="tw:mb-3">{breadcrumbEl}</div>}
          {renderHeaderCard(
            currentClassification,
            isAiMode ? breadcrumbEl : undefined
          )}
        </>
      );
    }

    function renderTagsPanel() {
      return isEmpty(tags) &&
        (!isLoading || currentClassification?.termCount === 0) ? (
        <Box className="tw:relative tw:min-h-[360px]">
          <NoDataPlaceholder
            actions={
              createPermission
                ? [
                    {
                      key: 'new-tag',
                      label: t('label.new-tag'),
                      color: 'primary',
                      iconLeading: Plus,
                      isDisabled: isClassificationDisabled,
                      onPress: handleAddNewTagClick,
                    },
                  ]
                : undefined
            }
            description={t('message.add-first-tag-description')}
            icon={<Tag01 className="tw:text-fg-warning-primary" />}
            title={t('label.add-the-first-tag')}
          />
        </Box>
      ) : (
        <Table
          sticky
          columns={tableColumn}
          containerClassName="tw:flex tw:flex-col tw:rounded-xl tw:border-subtle"
          customPaginationProps={{
            currentPage,
            isLoading,
            pageSize,
            paging,
            showPagination,
            pagingHandler: handleTagsPageChange,
            onShowSizeChange: handlePageSizeChange,
          }}
          data-testid="table"
          dataSource={tags}
          loading={isLoading}
          pagination={false}
          rowKey="id"
          scroll={{ x: 'max-content' }}
          scrollContainerClassName="tw:flex-1 tw:min-h-0 tw:overflow-y-auto"
          size="small"
        />
      );
    }

    function renderClassificationBody() {
      if (!currentClassification) {
        return null;
      }

      return (
        <GenericProvider<Classification>
          data={currentClassification}
          isVersionView={isVersionView}
          permissions={classificationPermissions}
          type={EntityType.CLASSIFICATION as CustomizeEntityType}
          onUpdate={(updatedData: Classification) =>
            Promise.resolve(handleUpdateClassification?.(updatedData))
          }>
          <div className="classification-details-content tw:mt-4 tw:flex tw:min-h-0 tw:flex-1 tw:gap-4">
            <div className="classification-details-card tw:flex tw:min-w-0 tw:flex-3 tw:flex-col">
              <div className="m-b-sm" data-testid="description-container">
                <Description
                  wrapInCard
                  description={description}
                  entityName={getEntityName(currentClassification)}
                  entityType={EntityType.CLASSIFICATION}
                  hasEditAccess={editDescriptionPermission}
                  isDescriptionExpanded={isEmpty(tags)}
                  showCommentsIcon={false}
                  onDescriptionUpdate={handleUpdateDescription}
                />
              </div>

              {renderTagsPanel()}
            </div>
            <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:gap-5">
              <DomainLabel
                multiple
                showDomainHeading
                afterDomainUpdateAction={(updated) =>
                  handleClassificationDomainsUpdate?.(
                    updated.id,
                    updated.domains
                  )
                }
                domains={currentClassification.domains}
                entityFqn={currentClassification.fullyQualifiedName ?? ''}
                entityId={currentClassification.id}
                entityType={EntityType.CLASSIFICATION}
                hasPermission={!isVersionView && editDomainPermission}
                key={currentClassification.id}
                variant="widget"
              />
              <WidgetCard
                dataTestId="classification-owner-name"
                headerExtra={
                  !isVersionView && editOwnerPermission ? (
                    <UserTeamSelectableList
                      hasPermission={Boolean(editOwnerPermission)}
                      listHeight={200}
                      multiple={{
                        user: entityRules.canAddMultipleUserOwners,
                        team: entityRules.canAddMultipleTeamOwner,
                      }}
                      owner={currentClassification.owners}
                      onUpdate={async (updatedOwners?: EntityReference[]) => {
                        handleUpdateClassification?.({
                          ...currentClassification,
                          owners: updatedOwners,
                        });
                      }}>
                      {isEmpty(currentClassification.owners) ? (
                        <ButtonUtility
                          data-testid="add-owner"
                          icon={Plus}
                          tooltip={t('label.add-entity', {
                            entity: t('label.owner-plural'),
                          })}
                        />
                      ) : (
                        <ButtonUtility
                          data-testid="edit-owner"
                          icon={Edit01}
                          tooltip={t('label.edit-entity', {
                            entity: t('label.owner-plural'),
                          })}
                        />
                      )}
                    </UserTeamSelectableList>
                  ) : null
                }
                isExpandDisabled={isEmpty(currentClassification.owners)}
                title={t('label.owner-plural')}>
                <Owner owners={currentClassification.owners ?? []} />
              </WidgetCard>
              {tagClassBase.getClassificationReviewerWidget()}
            </div>
          </div>
        </GenericProvider>
      );
    }

    return (
      <div
        className="h-full classification-details-container"
        data-testid="tags-container">
        {renderHeaderRow()}

        {!currentClassification && isClassificationLoading && <Loader />}
        {renderClassificationBody()}
      </div>
    );
  }
);

export default ClassificationDetails;
