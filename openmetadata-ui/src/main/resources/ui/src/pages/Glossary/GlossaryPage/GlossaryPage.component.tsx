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

import { Button as CoreButton } from '@openmetadata/ui-core-components';
import {
  BookOpen01,
  Data,
  File02,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty, noop } from 'lodash';
import { RefObject, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { DeleteType } from '../../../components/common/DeleteWidget/DeleteWidget.interface';
import FeaturesPlaceholder from '../../../components/common/EmptyPlaceholder/FeaturesPlaceholder';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import ResizableLeftPanels from '../../../components/common/ResizablePanels/ResizableLeftPanels';
import { EntityDetailsObjectInterface } from '../../../components/Explore/ExplorePage.interface';
import GlossaryV1 from '../../../components/Glossary/GlossaryV1.component';
import { useGlossaryCreateDrawer } from '../../../components/Glossary/hooks/useGlossaryCreateDrawer';
import {
  ModifiedGlossary,
  useGlossaryStore,
} from '../../../components/Glossary/useGlossary.store';
import SuggestionsProvider from '../../../components/Suggestions/SuggestionsProvider/SuggestionsProvider';
import { FQN_SEPARATOR_CHAR } from '../../../constants/char.constants';
import { PAGE_SIZE_LARGE, pagingObject } from '../../../constants/constants';
import { LEARNING_PAGE_IDS } from '../../../constants/Learning.constants';
import { observerOptions } from '../../../constants/Mydata.constants';
import {
  useAsyncDeleteProvider,
  useOnAsyncDeleteCompleted,
} from '../../../context/AsyncDeleteProvider/AsyncDeleteProvider';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ClientErrors } from '../../../enums/Axios.enum';
import {
  EntityAction,
  EntityType,
  TabSpecificField,
} from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Glossary } from '../../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { Operation } from '../../../generated/entity/policies/policy';
import { Paging } from '../../../generated/type/paging';
import { withPageLayout } from '../../../hoc/withPageLayout';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useElementInView } from '../../../hooks/useElementInView';
import { useFqn } from '../../../hooks/useFqn';
import { VotingDataProps } from '../../../interface/entity/vote.interface';
import {
  getGlossariesByName,
  getGlossariesList,
  patchGlossaries,
  patchGlossaryTerm,
  updateGlossaryTermVotes,
  updateGlossaryVotes,
} from '../../../rest/glossaryAPI';
import {
  glossaryTermQueryFn,
  glossaryTermQueryKey,
  GLOSSARY_TERM_DEFAULT_FIELDS,
} from '../../../rest/queries/glossaryTermQuery';
import { getEntityMissingMessage } from '../../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import Fqn from '../../../utils/Fqn';
import { checkPermission } from '../../../utils/PermissionsUtils';
import { getGlossaryPath } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import GlossaryLeftPanel from '../GlossaryLeftPanel/GlossaryLeftPanel.component';

const GLOSSARY_LIST_FIELDS = [
  TabSpecificField.OWNERS,
  TabSpecificField.TAGS,
  TabSpecificField.REVIEWERS,
  TabSpecificField.VOTES,
  TabSpecificField.DOMAINS,
  TabSpecificField.TERM_COUNT,
  TabSpecificField.PROPERTY_DEFINITIONS,
];

const GlossaryPage = () => {
  const { permissions, getEntityPermissionByFqn } = usePermissionProvider();
  const { fqn: glossaryFqn } = useFqn();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { handleOnAsyncEntityDeleteConfirm } = useAsyncDeleteProvider();
  const { action } = useRequiredParams<{ action: EntityAction }>();
  const [initialised, setInitialised] = useState(false);

  const [isLoading, setIsLoading] = useState(true);
  const [isMoreGlossaryLoading, setIsMoreGlossaryLoading] =
    useState<boolean>(false);
  const [elementRef, isInView] = useElementInView({
    ...observerOptions,
    root: document.querySelector('#panel-container'),
    rootMargin: '0px 0px 2px 0px',
  });
  const { paging, pageSize, handlePagingChange } = usePaging();

  const [previewAsset, setPreviewAsset] =
    useState<EntityDetailsObjectInterface>();

  const {
    glossaries,
    setGlossaries,
    activeGlossary,
    setActiveGlossary,
    updateActiveGlossary,
    updateGlossary: updateGlossaryInList,
  } = useGlossaryStore();

  const isImportAction = useMemo(
    () => action === EntityAction.IMPORT,
    [action]
  );

  const isGlossaryActive = useMemo(() => {
    if (glossaryFqn) {
      return Fqn.split(glossaryFqn).length === 1;
    }

    return true;
  }, [glossaryFqn]);

  const createGlossaryPermission = useMemo(
    () =>
      checkPermission(
        Operation.Create,
        isGlossaryActive
          ? ResourceEntity.GLOSSARY
          : ResourceEntity.GLOSSARY_TERM,
        permissions
      ),
    [permissions, isGlossaryActive]
  );

  const fetchGlossaryList = useCallback(
    async (startAfter?: string, targetFqn?: string) => {
      try {
        let allGlossaries: Glossary[] = [];
        // `startAfter` lets a caller force a page-1 refresh by passing `''`,
        // bypassing a stale `paging.after` captured in this callback's deps.
        let nextPage = startAfter ?? paging.after;
        const lookupFqn = targetFqn ?? glossaryFqn;
        let isGlossaryFound = false;
        let settledPaging: Paging | undefined;
        setIsLoading(true);

        do {
          const { data, paging: glossaryPaging } = await getGlossariesList({
            fields: GLOSSARY_LIST_FIELDS,
            limit: PAGE_SIZE_LARGE,
            ...(nextPage && { after: nextPage }),
          });

          allGlossaries = [...allGlossaries, ...data];

          if (lookupFqn) {
            isGlossaryFound = allGlossaries.some(
              (item) => item.fullyQualifiedName === lookupFqn
            );
          } else {
            isGlossaryFound = true; // limit to first 50 records only if no glossaryFqn
          }

          nextPage = glossaryPaging?.after;
          settledPaging = glossaryPaging;
        } while (nextPage && !isGlossaryFound);

        setGlossaries(allGlossaries);

        if (settledPaging) {
          handlePagingChange(settledPaging);
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
        setInitialised(true);
      }
    },
    [paging.after, glossaryFqn]
  );

  // Post-create refresher: reset paging state and force a page-1 fetch so the
  // refresh does not reuse the stale `paging.after` cursor captured by
  // `fetchGlossaryList` (which would otherwise discard all pre-cursor pages
  // via the `setGlossaries(allGlossaries)` replace). `newFqn` is the freshly
  // created glossary's FQN, used as the loop's stop target so the new entry is
  // guaranteed to land in the refreshed list regardless of where it sorts.
  const refreshGlossaryListAfterCreate = useCallback(
    async (newFqn?: string) => {
      handlePagingChange(pagingObject);
      await fetchGlossaryList('', newFqn);
    },
    [fetchGlossaryList, handlePagingChange]
  );

  const fetchNextGlossaryItems = async (after?: string) => {
    try {
      let allGlossaries: Glossary[] = glossaries;

      setIsMoreGlossaryLoading(true);

      const { data, paging: glossaryPaging } = await getGlossariesList({
        fields: GLOSSARY_LIST_FIELDS,
        limit: PAGE_SIZE_LARGE,
        after: after,
      });

      allGlossaries = [...allGlossaries, ...data];
      handlePagingChange(glossaryPaging);

      setGlossaries(allGlossaries);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsMoreGlossaryLoading(false);
    }
  };

  const { formDrawer: addGlossaryDrawer, openDrawer: handleAddGlossaryClick } =
    useGlossaryCreateDrawer(refreshGlossaryListAfterCreate);

  useEffect(() => {
    if (!initialised) {
      fetchGlossaryList();
    }
  }, [initialised]);

  // GlossaryV1 reads the same cached permission by FQN; asking here starts it with the glossary
  // request instead of after the glossary resolves. A failure is reported there.
  useEffect(() => {
    if (glossaryFqn) {
      getEntityPermissionByFqn(
        isGlossaryActive
          ? ResourceEntity.GLOSSARY
          : ResourceEntity.GLOSSARY_TERM,
        glossaryFqn
      ).catch(noop);
    }
  }, [glossaryFqn, isGlossaryActive, getEntityPermissionByFqn]);

  useEffect(() => {
    if (paging?.after && isInView && !isMoreGlossaryLoading) {
      fetchNextGlossaryItems(paging.after);
    }
  }, [paging, isInView, isMoreGlossaryLoading, pageSize]);

  const glossaryTermCacheKey = useMemo(
    () => glossaryTermQueryKey(glossaryFqn, GLOSSARY_TERM_DEFAULT_FIELDS),
    [glossaryFqn]
  );

  const { isTermView, isGlossaryView } = useMemo(() => {
    const hasFqn = Boolean(glossaryFqn);

    return {
      isTermView: !isGlossaryActive && hasFqn,
      isGlossaryView: isGlossaryActive && hasFqn,
    };
  }, [isGlossaryActive, glossaryFqn]);

  // When the list has already fetched this glossary, use it directly and skip
  // the redundant FQN lookup. Checked against the live Zustand list so the
  // optimisation kicks in as soon as any list page returns the entry — without
  // waiting for the full list to paginate — and the FQN query still fires
  // immediately for non-existent FQNs, preserving fast 404 behaviour.
  const glossaryFoundInList = useMemo(
    () => glossaries.find((g) => g.fullyQualifiedName === glossaryFqn),
    [glossaries, glossaryFqn]
  );

  const {
    data: glossaryTermDetails,
    isFetching: glossaryTermFetching,
    error: glossaryTermError,
  } = useQuery({
    queryKey: glossaryTermCacheKey,
    queryFn: glossaryTermQueryFn(glossaryFqn, GLOSSARY_TERM_DEFAULT_FIELDS),
    enabled: isTermView,
  });

  const glossaryQueryEnabled = useMemo(
    () => isGlossaryView && !glossaryFoundInList,
    [isGlossaryView, glossaryFoundInList]
  );

  // Resolve the active glossary by FQN so a nonexistent FQN produces a real
  // 404 instead of silently rendering the first glossary from the list.
  // Skipped when glossaryFoundInList is truthy — the list data is sufficient.
  const {
    data: glossaryFetchedDetails,
    isFetching: glossaryFetching,
    error: glossaryError,
  } = useQuery({
    queryKey: ['glossary', glossaryFqn] as const,
    queryFn: () =>
      getGlossariesByName(glossaryFqn, { fields: GLOSSARY_LIST_FIELDS }),
    enabled: glossaryQueryEnabled,
  });

  const glossaryDetails = useMemo(
    () => glossaryFoundInList ?? glossaryFetchedDetails,
    [glossaryFoundInList, glossaryFetchedDetails]
  );

  const setGlossaryTermDetails = useCallback(
    (
      updater:
        | GlossaryTerm
        | undefined
        | ((prev: GlossaryTerm | undefined) => GlossaryTerm | undefined)
    ) => {
      queryClient.setQueryData<GlossaryTerm | undefined>(
        glossaryTermCacheKey,
        updater
      );
    },
    [queryClient, glossaryTermCacheKey]
  );

  const refetchActiveGlossaryTerm = useCallback(
    () => queryClient.invalidateQueries({ queryKey: glossaryTermCacheKey }),
    [queryClient, glossaryTermCacheKey]
  );

  // Sync the fetched term into the Zustand store consumed by {@code GlossaryV1}. The
  // store is also written to by the glossary-list code path below, so the two writers
  // share a single sink rather than the component branching on isGlossaryActive twice.
  useEffect(() => {
    if (isTermView && glossaryTermDetails) {
      setActiveGlossary(glossaryTermDetails as ModifiedGlossary);
    }
  }, [isTermView, glossaryTermDetails, setActiveGlossary]);

  // Sync the FQN-resolved glossary into the store. Only a real glossary lands
  // here; a nonexistent FQN errors out and falls through to the not-found state.
  useEffect(() => {
    if (isGlossaryView && glossaryDetails) {
      setActiveGlossary(glossaryDetails as ModifiedGlossary);
    }
  }, [isGlossaryView, glossaryDetails, setActiveGlossary]);

  // No FQN in the URL: land on the first glossary from the list.
  useEffect(() => {
    if (glossaries.length && isGlossaryActive && isEmpty(glossaryFqn)) {
      setActiveGlossary(glossaries[0]);
      if (glossaries[0].fullyQualifiedName) {
        navigate(getGlossaryPath(glossaries[0].fullyQualifiedName), {
          replace: true,
        });
      }
    }
  }, [isGlossaryActive, glossaryFqn, glossaries, navigate, setActiveGlossary]);

  const isTermNotFound = useMemo(
    () =>
      isTermView &&
      (glossaryTermError as AxiosError | undefined)?.response?.status === 404,
    [isTermView, glossaryTermError]
  );

  const isGlossaryNotFound = useMemo(
    () =>
      isGlossaryView &&
      (glossaryError as AxiosError | undefined)?.response?.status === 404,
    [isGlossaryView, glossaryError]
  );

  // A refused glossary or term renders the page's empty state, not a permission
  // screen: the backend decides what the caller may read.
  const isEntityRefused = useMemo(
    () =>
      (
        (isTermView ? glossaryTermError : isGlossaryView && glossaryError) as
          | AxiosError
          | undefined
      )?.response?.status === ClientErrors.FORBIDDEN,
    [isTermView, isGlossaryView, glossaryTermError, glossaryError]
  );

  const isRightPanelLoading = useMemo(() => {
    // A confirmed 404 or 403 must surface immediately — do not keep the right
    // panel in a loading state while the sidebar list is still paginating.
    if (isGlossaryNotFound || isTermNotFound || isEntityRefused) {
      return false;
    }
    // A term page does not show the glossary list, so it does not wait for it.
    if (!glossaries.length && !isTermView) {
      return true;
    }
    if (isTermView) {
      // Background refetches (e.g. after accepting a suggestion) keep the term
      // mounted so its tab, scroll and suggestion state survive.
      return glossaryTermFetching && !glossaryTermDetails;
    }
    if (isGlossaryView) {
      return glossaryFetching;
    }

    return false;
  }, [
    isGlossaryNotFound,
    isTermNotFound,
    isEntityRefused,
    glossaries.length,
    isTermView,
    glossaryTermFetching,
    glossaryTermDetails,
    isGlossaryView,
    glossaryFetching,
  ]);

  const showFullPageLoader = useMemo(
    () =>
      isLoading && !isGlossaryNotFound && !isTermNotFound && !isEntityRefused,
    [isLoading, isGlossaryNotFound, isTermNotFound, isEntityRefused]
  );

  const updateGlossary = useCallback(
    async (updatedData: Glossary) => {
      const jsonPatch = compare(activeGlossary as Glossary, updatedData);

      try {
        const response = await patchGlossaries(activeGlossary?.id, jsonPatch);

        updateActiveGlossary({ ...updatedData, ...response });

        if (activeGlossary?.name !== updatedData.name) {
          navigate(getGlossaryPath(response.fullyQualifiedName));
          fetchGlossaryList();
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [activeGlossary, updateActiveGlossary, navigate, fetchGlossaryList]
  );

  const updateVote = useCallback(
    async (data: VotingDataProps) => {
      try {
        const isGlossaryEntity =
          Fqn.split(activeGlossary?.fullyQualifiedName ?? '').length <= 1;

        if (isGlossaryEntity) {
          const {
            entity: { votes },
          } = await updateGlossaryVotes(activeGlossary?.id ?? '', data);
          updateActiveGlossary({ votes });
        } else {
          const {
            entity: { votes },
          } = await updateGlossaryTermVotes(activeGlossary?.id ?? '', data);
          updateActiveGlossary({ votes });
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [updateActiveGlossary, activeGlossary]
  );

  const handleGlossaryDelete = useCallback(
    async (id: string) => {
      try {
        await handleOnAsyncEntityDeleteConfirm({
          entityName: activeGlossary?.name,
          entityId: id,
          entityType: EntityType.GLOSSARY,
          deleteType: DeleteType.HARD_DELETE,
          prepareType: true,
          isRecursiveDelete: true,
          onDeleteFailure: fetchGlossaryList,
        });

        // check updated glossary list after deletion
        const updatedGlossaries = glossaries.filter((item) => item.id !== id);
        setGlossaries(updatedGlossaries);
        const glossaryPath =
          updatedGlossaries.length > 0
            ? getGlossaryPath(updatedGlossaries[0].fullyQualifiedName)
            : getGlossaryPath();

        navigate(glossaryPath);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.delete-entity-error', {
            entity: t('label.glossary'),
          })
        );
      }
    },
    [glossaries, activeGlossary, fetchGlossaryList]
  );

  const handleGlossaryTermUpdate = useCallback(
    async (updatedData: GlossaryTerm) => {
      const jsonPatch = compare(activeGlossary as GlossaryTerm, updatedData);
      if (isEmpty(jsonPatch)) {
        return;
      }

      const shouldRefreshTerms = jsonPatch.some((patch) =>
        patch.path.startsWith('/owners')
      );

      try {
        const response = await patchGlossaryTerm(activeGlossary?.id, jsonPatch);
        if (response) {
          setActiveGlossary(response as ModifiedGlossary);
          setGlossaryTermDetails(response);
          if (activeGlossary?.name !== updatedData.name) {
            navigate(getGlossaryPath(response.fullyQualifiedName));
            fetchGlossaryList();
          }
          if (shouldRefreshTerms) {
            refetchActiveGlossaryTerm();
          }
        } else {
          throw t('server.entity-updating-error', {
            entity: t('label.glossary-term'),
          });
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [activeGlossary, setGlossaryTermDetails, refetchActiveGlossaryTerm]
  );

  // Re-reads the open glossary so its term count follows a term delete.
  const refreshRootGlossaryInList = useCallback(async () => {
    const rootFqn = glossaryFqn ? Fqn.split(glossaryFqn)[0] : undefined;
    if (rootFqn) {
      updateGlossaryInList(
        await getGlossariesByName(rootFqn, { fields: GLOSSARY_LIST_FIELDS })
      );
    }
  }, [glossaryFqn, updateGlossaryInList]);

  // The term delete above reads the count while the job is still queued.
  const refreshRootGlossaryAfterAsyncDelete = useCallback(async () => {
    try {
      await refreshRootGlossaryInList();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [refreshRootGlossaryInList]);

  useOnAsyncDeleteCompleted(refreshRootGlossaryAfterAsyncDelete);

  const handleGlossaryTermDelete = useCallback(
    async (id: string) => {
      try {
        await handleOnAsyncEntityDeleteConfirm({
          entityName: activeGlossary?.name,
          entityId: id,
          entityType: EntityType.GLOSSARY_TERM,
          deleteType: DeleteType.HARD_DELETE,
          prepareType: true,
          isRecursiveDelete: true,
          onDeleteFailure: fetchGlossaryList,
        });

        let fqn;
        if (glossaryFqn) {
          const fqnArr = Fqn.split(glossaryFqn);
          fqnArr.pop();
          fqn = fqnArr.join(FQN_SEPARATOR_CHAR);
        }
        navigate(getGlossaryPath(fqn));
        await refreshRootGlossaryInList();
      } catch (err) {
        showErrorToast(
          err as AxiosError,
          t('server.delete-entity-error', {
            entity: t('label.glossary-term'),
          })
        );
      }
    },
    [glossaryFqn, activeGlossary, fetchGlossaryList, refreshRootGlossaryInList]
  );

  const handleAssetClick = useCallback(
    (asset?: EntityDetailsObjectInterface) => {
      setPreviewAsset(asset);
    },
    []
  );

  if (showFullPageLoader) {
    return <Loader />;
  }

  const renderEmptyStateFooter = () => {
    if (!createGlossaryPermission) {
      return undefined;
    }

    return (
      <CoreButton
        color="primary"
        data-testid="add-glossary"
        iconLeading={Plus}
        size="sm"
        onPress={handleAddGlossaryClick}>
        {t('label.add-entity', { entity: t('label.glossary') })}
      </CoreButton>
    );
  };

  if (glossaries.length === 0 && !isLoading && !isTermView) {
    return (
      <div className="content-height-with-resizable-panel tw:relative tw:overflow-hidden tw:rounded-lg tw:bg-primary">
        {addGlossaryDrawer}
        <FeaturesPlaceholder
          description={t('message.glossary-empty-description')}
          features={[
            {
              key: 'create-glossary',
              icon: <BookOpen01 className="tw:text-fg-brand-primary" />,
              title: t('label.create-a-glossary'),
              description: t('message.create-a-glossary-description'),
            },
            {
              key: 'add-terms',
              icon: <File02 className="tw:text-fg-warning-primary" />,
              title: t('label.add-terms'),
              description: t('message.add-terms-description'),
            },
            {
              key: 'link-to-data',
              icon: <Data className="tw:text-fg-success-primary" />,
              title: t('label.link-them-to-data'),
              description: t('message.link-them-to-data-description'),
            },
          ]}
          footer={renderEmptyStateFooter()}
          title={t('message.build-your-business-dictionary')}
        />
      </div>
    );
  }

  const renderGlossaryElement = () => {
    if (isRightPanelLoading) {
      return <Loader />;
    }
    if (isEntityRefused) {
      return (
        <div className="content-height-with-resizable-panel tw:relative">
          <NoDataPlaceholder />
        </div>
      );
    }
    if (isTermNotFound || isGlossaryNotFound) {
      return (
        <div className="content-height-with-resizable-panel tw:relative">
          <NoDataPlaceholder
            title={getEntityMissingMessage(
              isGlossaryNotFound
                ? t('label.glossary')
                : t('label.glossary-term'),
              glossaryFqn
            )}
          />
        </div>
      );
    }

    const glossaryV1 = (
      <GlossaryV1
        isGlossaryActive={isGlossaryActive}
        isSummaryPanelOpen={Boolean(previewAsset)}
        isVersionsView={false}
        refreshActiveGlossaryTerm={refetchActiveGlossaryTerm}
        refreshGlossaryList={fetchGlossaryList}
        selectedData={activeGlossary as Glossary}
        updateGlossary={updateGlossary}
        updateVote={updateVote}
        onAssetClick={handleAssetClick}
        onGlossaryDelete={handleGlossaryDelete}
        onGlossaryTermDelete={handleGlossaryTermDelete}
        onGlossaryTermUpdate={handleGlossaryTermUpdate}
      />
    );

    return isTermView ? (
      <SuggestionsProvider entityType={EntityType.GLOSSARY_TERM}>
        {glossaryV1}
      </SuggestionsProvider>
    ) : (
      glossaryV1
    );
  };

  const glossaryElement = renderGlossaryElement();

  const resizableLayout = isGlossaryActive ? (
    <ResizableLeftPanels
      showLearningIcon
      className="content-height-with-resizable-panel"
      firstPanel={{
        className:
          'content-resizable-panel-container' + (previewAsset ? ' m-r-lg' : ''),
        minWidth: 280,
        flex: 0.13,
        title: t('label.glossary'),
        children: (
          <>
            <GlossaryLeftPanel
              glossaries={glossaries}
              onAddGlossary={handleAddGlossaryClick}
            />
            <div
              className="w-full"
              data-testid="glossary-left-panel-scroller"
              id="observer-element"
              ref={elementRef as RefObject<HTMLDivElement>}
            />
            {isMoreGlossaryLoading && <Loader />}
          </>
        ),
      }}
      hideFirstPanel={isImportAction}
      learningPageId={LEARNING_PAGE_IDS.GLOSSARY}
      learningTitle={t('label.glossary')}
      pageTitle={getEntityName(activeGlossary)}
      secondPanel={{
        children: glossaryElement,
        className: 'content-resizable-panel-container',
        minWidth: 800,
        flex: 0.87,
      }}
    />
  ) : (
    glossaryElement
  );

  return (
    <div>
      {resizableLayout}
      {addGlossaryDrawer}
    </div>
  );
};

export default withPageLayout(GlossaryPage);
