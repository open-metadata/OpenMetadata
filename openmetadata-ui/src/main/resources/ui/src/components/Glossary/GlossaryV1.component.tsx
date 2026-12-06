/*
 *  Copyright 2022 Collate.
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

import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { cloneDeep, isEmpty } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../components/AppRouter/withActivityFeed';
import { PAGE_SIZE_LARGE } from '../../constants/constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { EntityAction, EntityTabs, EntityType } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Glossary } from '../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../generated/entity/data/glossaryTerm';
import { PageType } from '../../generated/system/ui/page';
import { refreshGlossaryProposals } from '../../hooks/governance/glossary/useGlossaryProposals';
import { useCustomPages } from '../../hooks/useCustomPages';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { VERSION_VIEW_GLOSSARY_PERMISSION } from '../../mocks/Glossary.mock';
import {
  addGlossaryTerm,
  getFirstLevelGlossaryTermsPaginated,
  ListGlossaryTermsParams,
  patchGlossaryTerm,
} from '../../rest/glossaryAPI';
import { updateGlossaryTermByFqn } from '../../utils/GlossaryPureUtils';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import { getGlossaryTermDetailsPath } from '../../utils/RouterUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import DeleteModal from '../common/DeleteModal/DeleteModal';
import PermissionPlaceholder from '../common/EmptyPlaceholder/PermissionPlaceholder';
import Loader from '../common/Loader/Loader';
import { GenericProvider } from '../Customization/GenericProvider/GenericProvider';
import { GlossaryTermForm } from './AddGlossaryTermForm/AddGlossaryTermForm.interface';
import GlossaryDetails from './GlossaryDetails/GlossaryDetails.component';
import GlossaryTermDrawer from './GlossaryTermDrawer/GlossaryTermDrawer';
import GlossaryTermsV1 from './GlossaryTerms/GlossaryTermsV1.component';
import { GlossaryV1Props } from './GlossaryV1.interfaces';
import './glossaryV1.less';
import { ModifiedGlossary, useGlossaryStore } from './useGlossary.store';

const getGlossaryCustomPageType = (isGlossaryActive: boolean) =>
  isGlossaryActive ? PageType.Glossary : PageType.GlossaryTerm;

const shouldShowGlossaryLoader = (
  isLoading: boolean,
  isPermissionLoading: boolean
) => isLoading || isPermissionLoading;

const shouldRenderGlossarySelectedData = (
  isLoading: boolean,
  isPermissionLoading: boolean,
  selectedData: Glossary | GlossaryTerm
) => !isLoading && !isPermissionLoading && !isEmpty(selectedData);

const getActiveGlossaryPermission = (
  isGlossaryActive: boolean,
  glossaryPermission: OperationPermission,
  glossaryTermPermission: OperationPermission
) => (isGlossaryActive ? glossaryPermission : glossaryTermPermission);

const getActiveGlossaryEntityType = (isGlossaryActive: boolean) =>
  isGlossaryActive ? EntityType.GLOSSARY : EntityType.GLOSSARY_TERM;

// A child added from a table row is created under that row's term, so its permission counts,
// not the permission of the glossary or term the page shows.
const useCanCreatePropertyUnder = (
  drawerTermFqn: string | undefined,
  isDrawerOpen: boolean,
  canCreateUnderOpenEntity: boolean
) => {
  const { canCreateProperty } = useEntityPermissions(
    ResourceEntity.GLOSSARY_TERM,
    drawerTermFqn ?? '',
    { enabled: isDrawerOpen && Boolean(drawerTermFqn) }
  );

  return drawerTermFqn ? canCreateProperty : canCreateUnderOpenEntity;
};

const GlossaryV1 = ({
  isGlossaryActive,
  selectedData,
  onGlossaryTermUpdate,
  updateGlossary,
  updateVote,
  onGlossaryDelete,
  onGlossaryTermDelete,
  isVersionsView,
  onAssetClick,
  isSummaryPanelOpen,
  refreshActiveGlossaryTerm,
  refreshGlossaryList,
}: GlossaryV1Props) => {
  const { t } = useTranslation();
  const { action, tab } = useRequiredParams<{
    action: EntityAction;
    glossaryName: string;
    tab: string;
  }>();
  const { customizedPage } = useCustomPages(
    getGlossaryCustomPageType(isGlossaryActive)
  );
  const navigate = useNavigate();
  const [activeGlossaryTerm, setActiveGlossaryTerm] =
    useState<GlossaryTerm | null>(null);
  const { getEntityPermission } = usePermissionProvider();
  const [isLoading, setIsLoading] = useState(true);
  const [isPermissionLoading, setIsPermissionLoading] = useState(false);
  const { setGlossaryFunctionRef } = useGlossaryStore();
  const [isTabExpanded, setIsTabExpanded] = useState(false);

  const [isDelete, setIsDelete] = useState<boolean>(false);

  const [glossaryPermission, setGlossaryPermission] =
    useState<OperationPermission>(DEFAULT_ENTITY_PERMISSION);

  const [glossaryTermPermission, setGlossaryTermPermission] =
    useState<OperationPermission>(DEFAULT_ENTITY_PERMISSION);

  const [isEditModalOpen, setIsEditModalOpen] = useState(false);

  const [editMode, setEditMode] = useState(false);

  const {
    activeGlossary,
    glossaryChildTerms,
    setGlossaryChildTerms,
    insertNewGlossaryTermToChildTerms,
    termsLoading,
    setTermsLoading,
  } = useGlossaryStore();

  const { id, fullyQualifiedName } = activeGlossary ?? {};

  const [afterCursor, setAfterCursor] = useState<string | undefined>(undefined);
  const [hasMore, setHasMore] = useState(true);

  const fetchGlossaryTerm = async (
    params?: ListGlossaryTermsParams,
    refresh?: boolean,
    append?: boolean
  ) => {
    if (!append) {
      refresh ? setTermsLoading(true) : setIsLoading(true);
    }

    try {
      const { data, paging } = await getFirstLevelGlossaryTermsPaginated(
        params?.glossary ?? params?.parent ?? '',
        PAGE_SIZE_LARGE,
        append ? afterCursor : undefined
      );

      if (append) {
        // Append to existing terms
        const currentTerms = glossaryChildTerms || [];
        const mergedTerms = [...currentTerms, ...(data as ModifiedGlossary[])];
        setGlossaryChildTerms(mergedTerms);
      } else {
        // Replace terms
        setGlossaryChildTerms(data as ModifiedGlossary[]);
      }

      // Update cursor for next page
      setAfterCursor(paging?.after);
      // Check if there are more terms to load
      setHasMore(paging?.after !== undefined);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      if (!append) {
        refresh ? setTermsLoading(false) : setIsLoading(false);
      }
    }
  };

  const fetchGlossaryPermission = async () => {
    try {
      const response = await getEntityPermission(
        ResourceEntity.GLOSSARY,
        selectedData?.id as string
      );
      setGlossaryPermission(response);

      return response;
    } catch (error) {
      showErrorToast(error as AxiosError);

      throw error;
    }
  };

  const fetchGlossaryTermPermission = async () => {
    try {
      const response = await getEntityPermission(
        ResourceEntity.GLOSSARY_TERM,
        selectedData?.id as string
      );
      setGlossaryTermPermission(response);

      return response;
    } catch (error) {
      showErrorToast(error as AxiosError);

      throw error;
    }
  };

  const handleDelete = async () => {
    const { id } = selectedData;
    if (isGlossaryActive) {
      await onGlossaryDelete(id);
    } else {
      await onGlossaryTermDelete(id);
    }
    setIsDelete(false);
  };

  const loadGlossaryTerms = useCallback(
    (refresh = false, append = false) => {
      fetchGlossaryTerm(
        isGlossaryActive
          ? { glossary: fullyQualifiedName }
          : { parent: fullyQualifiedName },
        refresh,
        append
      );
    },
    [fullyQualifiedName, isGlossaryActive, afterCursor]
  );

  const loadMoreTerms = useCallback(() => {
    if (hasMore && !termsLoading) {
      loadGlossaryTerms(false, true);
    }
  }, [hasMore, termsLoading, loadGlossaryTerms]);

  const handleGlossaryTermModalAction = useCallback(
    (editMode: boolean, glossaryTerm: GlossaryTerm | null) => {
      setEditMode(editMode);
      setActiveGlossaryTerm(glossaryTerm);
      setIsEditModalOpen(true);
    },
    []
  );

  const handleGlossaryTermDrawerClose = useCallback(
    () => setIsEditModalOpen(false),
    []
  );

  const updateGlossaryTermInStore = (updatedTerm: GlossaryTerm) => {
    const clonedTerms = cloneDeep(glossaryChildTerms);
    const updatedGlossaryTerms = updateGlossaryTermByFqn(
      clonedTerms,
      updatedTerm.fullyQualifiedName ?? '',
      updatedTerm as ModifiedGlossary
    );

    setGlossaryChildTerms(updatedGlossaryTerms);
  };

  const updateGlossaryTerm = async (
    currentData: GlossaryTerm,
    updatedData: GlossaryTerm
  ) => {
    const jsonPatch = compare(currentData, updatedData);
    const response = await patchGlossaryTerm(currentData?.id, jsonPatch);
    if (!response) {
      throw new Error(
        t('server.entity-updating-error', {
          entity: t('label.glossary-term'),
        })
      );
    } else {
      updateGlossaryTermInStore({
        ...response,
        // Since patch didn't respond with childrenCount preserve it from currentData
        childrenCount: currentData.childrenCount,
      });
      setIsEditModalOpen(false);
      refreshGlossaryProposals();
    }
  };

  const onTermModalSuccess = useCallback(
    (term: GlossaryTerm) => {
      // Setting loading so that nested terms are rendered again on table with change
      setTermsLoading(true);
      // Update store with newly created term
      insertNewGlossaryTermToChildTerms(term);
      if (!isGlossaryActive && tab !== EntityTabs.GLOSSARY_TERMS) {
        navigate(
          getGlossaryTermDetailsPath(
            selectedData.fullyQualifiedName || '',
            EntityTabs.GLOSSARY_TERMS
          )
        );
      }
      // Close modal and set loading to false
      setIsEditModalOpen(false);
      setTermsLoading(false);
      refreshGlossaryProposals();
      // Refresh glossary list to update term count
      if (isGlossaryActive && refreshGlossaryList) {
        refreshGlossaryList();
      }
    },
    [isGlossaryActive, tab, selectedData, refreshGlossaryList]
  );

  const handleGlossaryTermAdd = async (formData: GlossaryTermForm) => {
    // Create resolves related terms by FQN; the form carries them as TermRelation
    // edges (see resolveRelatedTerms), so flatten back to FQNs for the API.
    const relatedTermFqns = formData.relatedTerms
      ?.map((relation) => relation.term?.fullyQualifiedName)
      .filter((fqn): fqn is string => Boolean(fqn));
    const term = await addGlossaryTerm({
      ...formData,
      relatedTerms: relatedTermFqns,
      glossary:
        activeGlossaryTerm?.glossary?.name ||
        (selectedData.fullyQualifiedName ?? ''),
      parent: activeGlossaryTerm?.fullyQualifiedName,
    });

    onTermModalSuccess(term);
  };

  const handleGlossaryTermSave = async (formData: GlossaryTermForm) => {
    const newTermData = cloneDeep(activeGlossaryTerm);
    if (editMode) {
      if (newTermData && activeGlossaryTerm) {
        const {
          name,
          displayName,
          description,
          synonyms,
          tags,
          references,
          mutuallyExclusive,
          reviewers,
          owners,
          relatedTerms,
          style,
        } = formData || {};

        newTermData.name = name;
        newTermData.style = style;
        newTermData.displayName = displayName;
        newTermData.description = description;
        newTermData.synonyms = synonyms;
        newTermData.tags = tags;
        newTermData.mutuallyExclusive = mutuallyExclusive;
        newTermData.reviewers = reviewers;
        newTermData.owners = owners;
        newTermData.references = references;
        // The form preserves the existing TermRelation metadata (relationType,
        // provenance, status, edge id) for relations the user did not change, so
        // assigning the array as-is keeps typed edges instead of downgrading them
        // to plain `relatedTo` on the server.
        newTermData.relatedTerms = relatedTerms;
        await updateGlossaryTerm(activeGlossaryTerm, newTermData);
      }
    } else {
      await handleGlossaryTermAdd(formData);
    }
  };

  const handleGlossaryUpdate = async (newGlossary: Glossary) => {
    const jsonPatch = compare(selectedData, newGlossary);

    const shouldRefreshTerms = jsonPatch.some((patch) =>
      patch.path.startsWith('/owners')
    );

    await updateGlossary(newGlossary);
    shouldRefreshTerms && loadGlossaryTerms(true);
  };

  const initPermissions = async () => {
    setIsPermissionLoading(true);
    const permissionFetch = isGlossaryActive
      ? fetchGlossaryPermission
      : fetchGlossaryTermPermission;

    try {
      if (isVersionsView) {
        const permission = VERSION_VIEW_GLOSSARY_PERMISSION;
        setGlossaryPermission(permission);
        setGlossaryTermPermission(permission);

        return permission;
      } else {
        return await permissionFetch();
      }
    } finally {
      setIsPermissionLoading(false);
    }
  };

  const initializeGlossary = async () => {
    try {
      const permission = await initPermissions();
      // Derived from the just-fetched return value, not the `glossaryPermission`/
      // `glossaryTermPermission` state: state updates are async, so reading state
      // here would race the pending update and see the previous permission.
      // `DEFAULT_ENTITY_PERMISSION` (all-false) fallback preserves the old
      // `permission?.ViewAll || permission?.ViewBasic` behavior for an
      // undefined/falsy return.
      if (
        getDerivedPermissionFlags(permission ?? DEFAULT_ENTITY_PERMISSION)
          .hasViewAccess
      ) {
        // Only load terms if we're viewing a glossary term, not a glossary
        // GlossaryTermTab handles pagination for glossaries
        if (!isGlossaryActive) {
          loadGlossaryTerms();
        } else {
          setIsLoading(false);
        }
      } else {
        setIsLoading(false);
      }
    } catch {
      // Permission fetch already showed an error toast; ensure loading state is cleared
      setIsLoading(false);
    }
  };

  useEffect(() => {
    if (id && !action) {
      // Clear terms and reset pagination when switching entities
      setGlossaryChildTerms([]);
      setAfterCursor(undefined);
      setHasMore(true);
      initializeGlossary();
    }

    // Cleanup on unmount
    return () => {
      setGlossaryChildTerms([]);
    };
  }, [id, isGlossaryActive, isVersionsView, action]);

  useEffect(() => {
    setGlossaryFunctionRef({
      onAddGlossaryTerm: (term) =>
        handleGlossaryTermModalAction(false, term ?? null),
      onEditGlossaryTerm: (term) =>
        handleGlossaryTermModalAction(true, term ?? null),
      refreshGlossaryTerms: () => loadGlossaryTerms(true),
      loadMoreTerms: loadMoreTerms,
    });
  }, [loadGlossaryTerms, handleGlossaryTermModalAction, loadMoreTerms]);

  const toggleTabExpanded = () => {
    setIsTabExpanded(!isTabExpanded);
  };

  // Local derivation over the fetched `glossaryPermission` state — this file fetches
  // its own permission (owner), but does so across two conditional resource types
  // (GLOSSARY / GLOSSARY_TERM, chosen by `isGlossaryActive`) plus a static
  // isVersionsView bypass, none of which fits the single-resource useEntityPermissions
  // shape cleanly. Deferred: fetch mechanism left untouched (out of scope for this
  // batch, per the DataQualityTab/TableProfilerProvider precedent), only the raw
  // ViewAll/ViewBasic reads convert.
  const glossaryFlags = useMemo(
    () => getDerivedPermissionFlags(glossaryPermission),
    [glossaryPermission]
  );

  const canCreateProperty = useCanCreatePropertyUnder(
    activeGlossaryTerm?.fullyQualifiedName,
    isEditModalOpen,
    getDerivedPermissionFlags(
      getActiveGlossaryPermission(
        isGlossaryActive,
        glossaryPermission,
        glossaryTermPermission
      ),
      selectedData?.deleted
    ).canCreateProperty
  );

  const glossaryContent = useMemo(() => {
    if (!glossaryFlags.hasViewAccess) {
      return (
        <div className="full-height">
          <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
            <PermissionPlaceholder
              data-testid="permission-error-placeholder"
              permissionValue={t('label.view-entity', {
                entity: t('label.glossary'),
              })}
            />
          </div>
        </div>
      );
    }

    return (
      <GlossaryDetails
        handleGlossaryDelete={onGlossaryDelete}
        isTabExpanded={isTabExpanded}
        isVersionView={isVersionsView}
        permissions={glossaryPermission}
        toggleTabExpanded={toggleTabExpanded}
        updateGlossary={handleGlossaryUpdate}
        updateVote={updateVote}
      />
    );
  }, [
    glossaryFlags.hasViewAccess,
    isTabExpanded,
    isVersionsView,
    onGlossaryDelete,
    handleGlossaryUpdate,
    updateVote,
  ]);

  const shouldRenderSelectedData = shouldRenderGlossarySelectedData(
    isLoading,
    isPermissionLoading,
    selectedData
  );

  return (
    <>
      {shouldShowGlossaryLoader(isLoading, isPermissionLoading) && <Loader />}

      <GenericProvider<Glossary | GlossaryTerm>
        currentVersionData={selectedData}
        customizedPage={customizedPage}
        data={selectedData}
        isTabExpanded={isTabExpanded}
        isVersionView={isVersionsView}
        permissions={getActiveGlossaryPermission(
          isGlossaryActive,
          glossaryPermission,
          glossaryTermPermission
        )}
        type={getActiveGlossaryEntityType(isGlossaryActive)}
        onUpdate={handleGlossaryUpdate}>
        {shouldRenderSelectedData &&
          (isGlossaryActive ? (
            glossaryContent
          ) : (
            <GlossaryTermsV1
              glossaryTerm={selectedData as GlossaryTerm}
              handleGlossaryTermDelete={onGlossaryTermDelete}
              handleGlossaryTermUpdate={onGlossaryTermUpdate}
              isSummaryPanelOpen={isSummaryPanelOpen}
              isTabExpanded={isTabExpanded}
              isVersionView={isVersionsView}
              refreshActiveGlossaryTerm={refreshActiveGlossaryTerm}
              toggleTabExpanded={toggleTabExpanded}
              updateVote={updateVote}
              onAssetClick={onAssetClick}
            />
          ))}
      </GenericProvider>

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

      {isEditModalOpen && (
        <GlossaryTermDrawer
          canCreateProperty={canCreateProperty}
          editMode={editMode}
          glossaryFQN={
            activeGlossaryTerm?.glossary?.fullyQualifiedName ??
            (isGlossaryActive ? selectedData.fullyQualifiedName : undefined)
          }
          glossaryTermFQN={activeGlossaryTerm?.fullyQualifiedName}
          onCancel={handleGlossaryTermDrawerClose}
          onSave={handleGlossaryTermSave}
        />
      )}
    </>
  );
};

export default withActivityFeed(GlossaryV1);
