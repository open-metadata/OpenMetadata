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
import {
  File06 as Articles,
  Lock01 as Lock,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { cloneDeep, debounce, isEqual, isNil, isUndefined } from 'lodash';
import { EntityTags } from 'Models';
import {
  FC,
  KeyboardEvent,
  lazy,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import ActivityFeedTabLabel from '../../../components/activity-feed/ActivityFeed/ActivityFeedTabLabel';
import { ActivityFeedTab } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.component';
import { ActivityFeedLayoutType } from '../../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import ActivityThreadPanel from '../../../components/ActivityFeed/ActivityThreadPanel/ActivityThreadPanel';
import BlockEditor from '../../../components/BlockEditor/BlockEditor';
import { BlockEditorRef } from '../../../components/BlockEditor/BlockEditor.interface';
import type {
  CustomPropertyProps,
  ExtentionEntitiesKeys,
} from '../../../components/common/CustomPropertyTable/CustomPropertyTable.interface';
import { EntityAttachmentProvider } from '../../../components/common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import TabsLabel from '../../../components/common/TabsLabel/TabsLabel.component';
import { GenericProvider } from '../../../components/Customization/GenericProvider/GenericProvider';
import {
  CREATE_PAGE_HASH,
  KNOWLEDGE_CENTER_CLASSIFICATION,
  LONG_DELAY,
  SHORT_DELAY,
} from '../../../constants/constants';
import { CustomizeEntityType } from '../../../constants/Customize.constants';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import {
  getKnowledgePageFields,
  isKnowledgePageFullWidthTab,
  KNOWLEDGE_PAGE_FIELDS,
  KNOWLEDGE_PAGE_UN_SAVED_CHANGE_STATE,
} from '../../../constants/KnowledgeCenter.constant';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { TagLabel } from '../../../generated/type/tagLabel';
import { useCurrentUserPreferences } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  ArticleDraft,
  useArticleDraftStore,
} from '../../../hooks/useArticleDraftStore';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  QueryVoteType,
  VotingDataProps,
} from '../../../interface/entity/vote.interface';
import { FeedCounts } from '../../../interface/feed.interface';
import {
  ContentChangeState,
  KnowledgeCenterPageProps,
  KnowledgePage,
  RecentlyViewedQuickLinks,
} from '../../../interface/knowledge-center.interface';
import {
  followKnowledgePage,
  getKnowledgePageByFqn,
  patchKnowledgePage,
  unFollowKnowledgePage,
  updateKnowledgePageVote,
} from '../../../rest/knowledgeCenterAPI';
import { stripPendingUploadNodes } from '../../../utils/BlockEditorPureUtils';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { withExtractionState } from '../../../utils/discovery/context-center/memoryExtraction.utils';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import i18n from '../../../utils/i18next/LocalUtil';
import { getKnowledgePageName } from '../../../utils/KnowledgePagePureUtils';
import {
  addToKnowledgeCenterRecentViewed,
  updateKnowledgeCenterRecentViewed,
} from '../../../utils/KnowledgePageUtils';
import { getTagsWithoutTier } from '../../../utils/TablePureUtils';
import tagClassBase from '../../../utils/TagClassBase';
import { createTagObject } from '../../../utils/TagsPureUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { withSuspenseFallback } from '../../AppRouter/withSuspenseFallback';
import { DomainMismatchAlert } from '../../common/DomainMismatchAlert/DomainMismatchAlert.component';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import KnowledgePageDetailRightPanel from '../KnowledgePageDetailRightPanel/KnowledgePageDetailRightPanel';
import { TitleComponent } from '../TitleComponent/TitleComponent';
import KnowledgePageDetailSkeleton from './KnowledgePageDetailSkeleton';

const CustomPropertyTable = withSuspenseFallback(
  lazy(() =>
    import('../../common/CustomPropertyTable/CustomPropertyTable').then(
      (module) => ({ default: module.CustomPropertyTable })
    )
  )
) as <T extends ExtentionEntitiesKeys>(
  props: CustomPropertyProps<T>
) => JSX.Element;

// Pure helper (module scope): decides whether a locally-stashed draft should be
// merged into the freshly fetched page, and produces the merged shape. Kept out of
// fetchKnowledgePage to keep that function's branching low.
function getDraftMergeCandidate(
  draft: ArticleDraft | undefined,
  response: KnowledgePage
): KnowledgePage | undefined {
  if (!draft) {
    return undefined;
  }

  const descriptionChanged =
    draft.description !== undefined &&
    draft.description !== response.description;
  const displayNameChanged =
    draft.displayName !== undefined &&
    draft.displayName !== response.displayName;
  const hasChanges = descriptionChanged || displayNameChanged;
  const serverChangedSinceDraft =
    draft.version !== undefined && draft.version !== response.version;

  if (!hasChanges || serverChangedSinceDraft) {
    return undefined;
  }

  return {
    ...response,
    description: draft.description ?? response.description,
    displayName: draft.displayName ?? response.displayName,
  };
}

interface KnowledgePageDetailComponentProps {
  onPageChange: (page: Partial<KnowledgeCenterPageProps>) => void;
  isRightPanelOpen?: boolean;
  onToggleRightPanel?: () => void;
  // Called after a successful save so the left-tree can re-fetch and reflect the
  // updatedAt-desc order (the edited page moves to the top of its branch).
  onArticleSaved?: () => void;
}

const KnowledgePageDetailComponent: FC<KnowledgePageDetailComponentProps> = ({
  onPageChange,
  isRightPanelOpen = true,
  onToggleRightPanel,
  onArticleSaved,
}) => {
  const { t } = i18n;
  const { hash } = useCustomLocation();
  const { currentUser } = useApplicationStore();
  const editorRef = useRef<BlockEditorRef>({} as BlockEditorRef);
  const titleRef = useRef<HTMLTextAreaElement>(null);
  const pendingSaveCountByArticleRef = useRef<Map<string, number>>(new Map());
  const extractionStateRequestRef = useRef(0);
  const knowledgePageIdRef = useRef<string | undefined>();
  const location = useLocation();
  const navigate = useNavigate();

  const { setDraft, removeDraft, getDraft } = useArticleDraftStore();
  const USERId = currentUser?.id ?? '';

  const { fqn, tab } = useRequiredParams<{ fqn: string; tab?: string }>();
  // Entity-only loading now (permission loading moved to useEntityPermissions below) — starts
  // `false` rather than the old shared `true`, since fetchPermission's own finally used to be
  // what settled this flag to `false` when view permission was denied and fetchKnowledgePage
  // never ran; that responsibility now belongs to isPermissionsLoading.
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [knowledgePage, setKnowledgePage] = useState<KnowledgePage>();
  // BlockEditor resets to its content prop whenever they differ, so save responses
  // (which update knowledgePage, the server's copy) must never reach it. It is
  // seeded on load and, since leaving the Content tab unmounts it, with the last
  // text it emitted when a tab change brings it back.
  const [editorSeed, setEditorSeed] = useState('');
  const editorTextRef = useRef('');
  const [activeTab, setActiveTab] = useState<string>(
    tab ?? EntityTabs.OVERVIEW
  );
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );

  const [threadLink, setThreadLink] = useState<string>('');
  const [contentChangeState, setContentChangeState] =
    useState<ContentChangeState>(ContentChangeState.SAVED);

  const {
    preferences: { recentlyViewedQuickLinks },
  } = useCurrentUserPreferences();
  const recentlyViewed =
    recentlyViewedQuickLinks as unknown as RecentlyViewedQuickLinks['data'];

  // Single useEntityPermissions call, by fqn — no genuine cycle: `hasViewAccess` gates the
  // `fetchKnowledgePage` effect below (mirrors the old `permissions.ViewAll ||
  // permissions.ViewBasic` gate exactly, now via the named flag), but `deleted` doesn't gate
  // the permission fetch itself — it only feeds the canEdit* flags, and `knowledgePage` is
  // component state independent of this hook, so referencing `knowledgePage?.deleted` here
  // creates no ordering/TDZ problem (contrast TableDetailsPageV1's two-call pattern).
  const {
    permissions,
    isLoading: isPermissionsLoading,
    error: permissionsError,
    hasViewAccess: hasViewPermission,
    canEditDescription,
    canEditDisplayName,
    canEditCustomFields,
    canViewCustomFields,
  } = useEntityPermissions(ResourceEntity.KNOWLEDGE_PAGE, fqn, {
    deleted: Boolean(knowledgePage?.deleted),
  });

  useEffect(() => {
    if (permissionsError) {
      showErrorToast(permissionsError as AxiosError);
    }
  }, [permissionsError]);

  // A body write changes whether the article reads Not processed, which its PATCH response omits.
  // Callers start it once their write is settled: it never holds a save or a load.
  const refreshExtractionState = useCallback(async (page: KnowledgePage) => {
    extractionStateRequestRef.current += 1;
    const request = extractionStateRequestRef.current;
    try {
      const read = await getKnowledgePageByFqn(page.fullyQualifiedName, {
        fields: KNOWLEDGE_PAGE_FIELDS.NEVER_EXTRACTED,
      });
      if (request === extractionStateRequestRef.current) {
        setKnowledgePage((prev) => withExtractionState(prev, read));
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, []);

  // What an Extract or Retry left: newer than any refresh still in flight, which it discards.
  const applyExtractionState = useCallback((page: KnowledgePage) => {
    extractionStateRequestRef.current += 1;
    setKnowledgePage((prev) => withExtractionState(prev, page));
  }, []);

  // Persists a locally-stashed draft (created while offline/unsaved) back to the
  // server once the canonical page has been fetched.
  const syncDraftedKnowledgePage = async (
    response: KnowledgePage,
    pageWithDraft: KnowledgePage
  ) => {
    try {
      const patch = compare(response, pageWithDraft);
      const saved = await patchKnowledgePage(response.id, patch);
      setKnowledgePage((prev) => {
        if (prev?.id !== response.id) {
          return prev;
        }

        return {
          ...(prev ?? response),
          description: saved.description,
          displayName: saved.displayName,
          version: saved.version,
        };
      });
      removeDraft(response.id);
      if (response.id === knowledgePageIdRef.current) {
        setContentChangeState(ContentChangeState.SAVED);
      }
      void refreshExtractionState(response);
    } catch (syncError) {
      showErrorToast(syncError as AxiosError);
      if (response.id === knowledgePageIdRef.current) {
        setContentChangeState(ContentChangeState.UN_SAVED);
      }
    }
  };

  const fetchKnowledgePage = async (fqn: string) => {
    setIsLoading(true);
    try {
      const response = await getKnowledgePageByFqn(fqn, {
        fields: getKnowledgePageFields([
          KNOWLEDGE_PAGE_FIELDS.RELATED_ARTICLES,
          KNOWLEDGE_PAGE_FIELDS.EDITORS,
          KNOWLEDGE_PAGE_FIELDS.PARENT,
          KNOWLEDGE_PAGE_FIELDS.EXTENSION,
          KNOWLEDGE_PAGE_FIELDS.NEVER_EXTRACTED,
        ]),
      });

      const draft = getDraft(response.id);
      const pageWithDraft = getDraftMergeCandidate(draft, response);

      if (pageWithDraft) {
        setKnowledgePage(pageWithDraft);
        editorTextRef.current = pageWithDraft.description ?? '';
        setEditorSeed(editorTextRef.current);
        await syncDraftedKnowledgePage(response, pageWithDraft);
      } else {
        setKnowledgePage(response);
        editorTextRef.current = response.description ?? '';
        setEditorSeed(editorTextRef.current);
        removeDraft(response.id);
      }

      addToKnowledgeCenterRecentViewed({ ...response, timestamp: 0 });
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  const updateVoteHandler = async (data: VotingDataProps, id: string) => {
    try {
      const { entity } = await updateKnowledgePageVote(id, data);

      setKnowledgePage((prev) => {
        const currentKnowledgePage = prev as KnowledgePage;

        return { ...currentKnowledgePage, votes: entity.votes };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const voteStatus = useMemo(() => {
    if (isUndefined(knowledgePage?.votes)) {
      return QueryVoteType.unVoted;
    }

    const upVoters = knowledgePage?.votes.upVoters || [];
    const downVoters = knowledgePage?.votes.downVoters || [];

    if (upVoters.some((user) => user.id === USERId)) {
      return QueryVoteType.votedUp;
    } else if (downVoters.some((user) => user.id === USERId)) {
      return QueryVoteType.votedDown;
    } else {
      return QueryVoteType.unVoted;
    }
  }, [knowledgePage, USERId]);

  const updateDelay = useMemo(
    () => (hash.slice(1) === CREATE_PAGE_HASH ? LONG_DELAY : SHORT_DELAY),
    [hash]
  );

  const handleVoteChange = async (type: VotingDataProps) => {
    let updatedVoteType;

    // current vote is same as selected vote, it means user is removing vote, else up/down voting
    if (voteStatus === type.updatedVoteType) {
      updatedVoteType = QueryVoteType.unVoted;
    } else {
      updatedVoteType = type.updatedVoteType;
    }

    knowledgePage &&
      (await updateVoteHandler({ updatedVoteType }, knowledgePage.id));
  };

  const { isFollowing, tags, displayName } = useMemo(
    () => ({
      isFollowing: Boolean(
        knowledgePage?.followers?.some(({ id }) => id === USERId)
      ),

      displayName: knowledgePage?.displayName ?? '',

      tags: getTagsWithoutTier(knowledgePage?.tags ?? []),
    }),
    [knowledgePage, USERId]
  );

  const handleToggleDelete = () => {
    setKnowledgePage((prev) => {
      if (!prev) {
        return prev;
      }

      return { ...prev, deleted: !prev?.deleted };
    });
  };

  const followKnowledgePageHandler = async (knowledgePageId: string) => {
    try {
      const res = await followKnowledgePage(knowledgePageId, USERId);
      const { newValue } = res.changeDescription.fieldsAdded[0];
      setKnowledgePage((prev) => {
        if (!prev) {
          return prev;
        }

        return {
          ...prev,
          followers: [...(prev?.followers ?? []), ...newValue],
        };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const unFollowKnowledgePageHandler = async (knowledgePageId: string) => {
    try {
      const res = await unFollowKnowledgePage(knowledgePageId, USERId);
      const { oldValue } = res.changeDescription.fieldsDeleted[0];

      setKnowledgePage((prev) => {
        if (!prev) {
          return prev;
        }

        return {
          ...prev,
          followers: (prev?.followers ?? []).filter(
            (follower) => follower.id !== oldValue[0].id
          ),
        };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleFollowChange = async () => {
    const knowledgePageId = knowledgePage?.id ?? '';

    if (isFollowing) {
      await unFollowKnowledgePageHandler(knowledgePageId);
    } else {
      await followKnowledgePageHandler(knowledgePageId);
    }
  };

  // Multiple saves (content/displayName) can be in flight at once since they
  // are debounced independently, and saves for an article the user has
  // navigated away from can still resolve in the background. Track pending
  // counts per article id so a stale save from a different article can
  // never mask or clear the currently displayed article's own pending count.
  const getPendingSaveCount = (articleId: string) =>
    pendingSaveCountByArticleRef.current.get(articleId) ?? 0;

  const beginTrackedSave = useCallback((articleId: string) => {
    pendingSaveCountByArticleRef.current.set(
      articleId,
      getPendingSaveCount(articleId) + 1
    );
    if (articleId === knowledgePageIdRef.current) {
      setContentChangeState(ContentChangeState.SAVING);
    }
  }, []);

  const endTrackedSave = useCallback(
    (savedArticleId: string, didSucceed: boolean) => {
      const remaining = Math.max(0, getPendingSaveCount(savedArticleId) - 1);
      if (remaining === 0) {
        pendingSaveCountByArticleRef.current.delete(savedArticleId);
        if (savedArticleId === knowledgePageIdRef.current) {
          setContentChangeState(
            didSucceed ? ContentChangeState.SAVED : ContentChangeState.UN_SAVED
          );
        }
        if (didSucceed) {
          removeDraft(savedArticleId);
        }
      } else {
        pendingSaveCountByArticleRef.current.set(savedArticleId, remaining);
      }
    },
    [removeDraft]
  );

  const updatedPageContent = useCallback(
    async (updatedContent: string) => {
      if (isUndefined(knowledgePage) || !canEditDescription) {
        return;
      }

      const currentKnowledgePage = cloneDeep(knowledgePage);
      const existingContent = currentKnowledgePage.description;

      if (existingContent === updatedContent) {
        return;
      }

      let didSucceed = false;
      try {
        beginTrackedSave(currentKnowledgePage.id);

        const updatedKnowledgePage: KnowledgePage = {
          ...currentKnowledgePage,
          description: updatedContent,
        };

        const patch = compare(currentKnowledgePage, updatedKnowledgePage);

        const response = await patchKnowledgePage(
          currentKnowledgePage.id,
          patch
        );

        setKnowledgePage((prev) => {
          if (prev?.id !== currentKnowledgePage.id) {
            return prev;
          }

          return {
            ...(prev ?? currentKnowledgePage),
            description: response.description,
            version: response.version,
          };
        });
        didSucceed = true;
        onArticleSaved?.();
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        endTrackedSave(currentKnowledgePage.id, didSucceed);
      }
      if (didSucceed) {
        void refreshExtractionState(currentKnowledgePage);
      }
    },
    [
      knowledgePage,
      setKnowledgePage,
      canEditDescription,
      beginTrackedSave,
      endTrackedSave,
      onArticleSaved,
      refreshExtractionState,
    ]
  );

  // One debouncer per delay, so no orphaned instance saves older text later. The
  // ref moves in an effect so the switch-time flush below still runs the previous
  // article's handler, not one built on the next article's unloaded permissions.
  const updatedPageContentRef = useRef(updatedPageContent);
  useEffect(() => {
    updatedPageContentRef.current = updatedPageContent;
  }, [updatedPageContent]);

  const handleContentSave = useMemo(
    () =>
      debounce(
        (content: string) => updatedPageContentRef.current(content),
        updateDelay
      ),
    [updateDelay]
  );

  const saveDraftContent = useCallback(
    debounce(
      (id: string, fqn: string, description: string, version?: number) => {
        setDraft(id, { description, fqn, version });
      },
      300
    ),
    [setDraft]
  );

  const handleContentOnChange = useCallback(
    (content: string) => {
      editorTextRef.current = content;
      const persistableContent = stripPendingUploadNodes(content);
      const isChanged = !isEqual(
        knowledgePage?.description ?? '',
        persistableContent
      );
      if (isChanged) {
        setContentChangeState(ContentChangeState.UN_SAVED);
        if (knowledgePage?.id) {
          saveDraftContent(
            knowledgePage.id,
            knowledgePage.fullyQualifiedName,
            persistableContent,
            knowledgePage.version
          );
        }
      } else if (
        !knowledgePage?.id ||
        getPendingSaveCount(knowledgePage.id) === 0
      ) {
        setContentChangeState(ContentChangeState.SAVED);
      }
      handleContentSave(persistableContent);
    },
    [knowledgePage, handleContentSave, saveDraftContent]
  );

  const updatePage = async (updatedKnowledgePage: KnowledgePage) => {
    if (isUndefined(knowledgePage)) {
      return;
    }
    const currentKnowledgePage = cloneDeep(knowledgePage);
    try {
      const patch = compare(currentKnowledgePage, updatedKnowledgePage);
      const response = await patchKnowledgePage(currentKnowledgePage.id, patch);

      setKnowledgePage((prev) => ({
        ...(prev ?? currentKnowledgePage),
        tags: response.tags,
        owners: response.owners,
        reviewers: response.reviewers,
        domains: response.domains,
        dataProducts: response.dataProducts,
        extension: response.extension,
        version: response.version,
      }));

      const existingDraft = getDraft(currentKnowledgePage.id);
      if (existingDraft) {
        setDraft(currentKnowledgePage.id, { version: response.version });
      }
      onArticleSaved?.();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const updatePageTag = async (selectedTags: EntityTags[]) => {
    if (isUndefined(knowledgePage) || isUndefined(selectedTags)) {
      return;
    }

    const updatedTags: TagLabel[] = createTagObject(selectedTags);
    const currentKnowledgePage = cloneDeep(knowledgePage);
    try {
      const updatedKnowledgePage: KnowledgePage = {
        ...currentKnowledgePage,
        tags: updatedTags,
      };
      const patch = compare(currentKnowledgePage, updatedKnowledgePage);

      const response = await patchKnowledgePage(currentKnowledgePage.id, patch);

      setKnowledgePage((prev) => ({
        ...(prev ?? currentKnowledgePage),
        tags: response.tags,
        version: response.version,
      }));

      const existingDraft = getDraft(currentKnowledgePage.id);
      if (existingDraft) {
        setDraft(currentKnowledgePage.id, { version: response.version });
      }
      onArticleSaved?.();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleDisplayNameUpdate = useCallback(
    async (updatedDisplayName: string) => {
      if (!knowledgePage || !canEditDisplayName) {
        return;
      }
      const currentKnowledgePage = cloneDeep(knowledgePage);
      const updatedKnowledgePage = {
        ...knowledgePage,
        displayName: updatedDisplayName.trim(),
      };

      let didSucceed = false;
      try {
        beginTrackedSave(currentKnowledgePage.id);

        const patch = compare(currentKnowledgePage, updatedKnowledgePage);

        const response = await patchKnowledgePage(
          currentKnowledgePage.id,
          patch
        );
        updateKnowledgeCenterRecentViewed(
          recentlyViewed.map((recentView) => {
            if (recentView.id === response.id) {
              return { ...recentView, displayName: response.displayName };
            }

            return recentView;
          })
        );

        setKnowledgePage((prev) => {
          if (prev?.id !== currentKnowledgePage.id) {
            return prev;
          }

          return {
            ...(prev ?? currentKnowledgePage),
            displayName: response.displayName,
            version: response.version,
          };
        });
        didSucceed = true;
        onArticleSaved?.();
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        endTrackedSave(currentKnowledgePage.id, didSucceed);
      }
    },
    [
      knowledgePage,
      setKnowledgePage,
      canEditDisplayName,
      beginTrackedSave,
      endTrackedSave,
      onArticleSaved,
    ]
  );

  const handleDisplayNameUpdateRef = useRef(handleDisplayNameUpdate);
  useEffect(() => {
    handleDisplayNameUpdateRef.current = handleDisplayNameUpdate;
  }, [handleDisplayNameUpdate]);

  const handleDisplayNameSave = useMemo(
    () =>
      debounce(
        (name: string) => handleDisplayNameUpdateRef.current(name),
        updateDelay
      ),
    [updateDelay]
  );

  // Pending text belongs to the article and delay it was typed under.
  useEffect(
    () => () => {
      handleContentSave.flush();
      handleDisplayNameSave.flush();
    },
    [handleContentSave, handleDisplayNameSave, fqn]
  );

  const saveDraftDisplayName = useCallback(
    debounce(
      (id: string, fqn: string, displayName: string, version?: number) => {
        setDraft(id, { displayName, fqn, version });
      },
      300
    ),
    [setDraft]
  );

  const handleSave = useCallback(() => {
    saveDraftContent.flush();
    saveDraftDisplayName.flush();
    handleDisplayNameSave.flush();
    handleContentSave.flush();
  }, [
    saveDraftContent,
    saveDraftDisplayName,
    handleDisplayNameSave,
    handleContentSave,
  ]);

  const handleDisplayNameChange = useCallback(
    (updatedDisplayName: string) => {
      const isChanged = !isEqual(
        knowledgePage?.displayName ?? '',
        updatedDisplayName
      );
      if (isChanged) {
        setContentChangeState(ContentChangeState.UN_SAVED);
        if (knowledgePage?.id) {
          saveDraftDisplayName(
            knowledgePage.id,
            knowledgePage.fullyQualifiedName,
            updatedDisplayName,
            knowledgePage.version
          );
        }
      } else if (
        !knowledgePage?.id ||
        getPendingSaveCount(knowledgePage.id) === 0
      ) {
        setContentChangeState(ContentChangeState.SAVED);
      }
      handleDisplayNameSave(updatedDisplayName);
    },
    [knowledgePage, handleDisplayNameSave, saveDraftDisplayName]
  );

  const handleRelatedEntitiesUpdate = async (
    updatedRelatedEntities: KnowledgePage['relatedEntities']
  ) => {
    if (isUndefined(knowledgePage)) {
      return;
    }

    const currentKnowledgePage = cloneDeep(knowledgePage);
    try {
      const updatedKnowledgePage: KnowledgePage = {
        ...currentKnowledgePage,
        relatedEntities: updatedRelatedEntities,
      };
      const patch = compare(currentKnowledgePage, updatedKnowledgePage);

      const response = await patchKnowledgePage(currentKnowledgePage.id, patch);

      setKnowledgePage((previousPage) => ({
        ...((previousPage ?? {}) as KnowledgePage),
        relatedEntities: response['relatedEntities'],
        version: response.version,
      }));

      const existingDraft = getDraft(currentKnowledgePage.id);
      if (existingDraft) {
        setDraft(currentKnowledgePage.id, { version: response.version });
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    if (knowledgePage?.fullyQualifiedName) {
      getFeedCounts(
        EntityType.KNOWLEDGE_PAGE,
        knowledgePage.fullyQualifiedName,
        handleFeedCount
      );
    }
  };

  const fetchTaskCounts = useCallback(() => {
    if (knowledgePage?.fullyQualifiedName) {
      fetchEntityTaskCountsInto(knowledgePage.fullyQualifiedName, setFeedCount);
    }
  }, [knowledgePage?.fullyQualifiedName]);

  const fetchActivityCount = useCallback(() => {
    if (knowledgePage?.fullyQualifiedName) {
      fetchEntityActivityCountInto(
        EntityType.KNOWLEDGE_PAGE,
        knowledgePage.fullyQualifiedName,
        setFeedCount
      );
    }
  }, [knowledgePage?.fullyQualifiedName]);

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      navigate(contextCenterClassBase.getArticlePath(fqn, activeKey));
      setActiveTab(activeKey);
      setEditorSeed(editorTextRef.current);
    }
  };

  const handleTitleKeyDown = (e: KeyboardEvent) => {
    if (e.shiftKey) {
      return;
    }
    if (e.key === 'Enter' || e.key === 'ArrowDown') {
      e.preventDefault();
      if (!isNil(editorRef.current.editor)) {
        editorRef.current.editor.commands.focus('start');
      }
    }
  };

  const tabs = useMemo(() => {
    const items = [
      {
        name: t('label.content'),
        label: <div data-testid="overview">{t('label.content')}</div>,
        key: EntityTabs.OVERVIEW,
        children: (
          <>
            <TitleComponent
              // eslint-disable-next-line jsx-a11y/no-autofocus -- focus the title input when creating a new page
              autoFocus={hash.slice(1) === CREATE_PAGE_HASH}
              placeholder={getKnowledgePageName(knowledgePage)}
              readOnly={!canEditDisplayName}
              ref={titleRef}
              value={displayName}
              onChange={handleDisplayNameChange}
              onKeyDown={handleTitleKeyDown}
            />
            <EntityAttachmentProvider
              allowFileUpload
              entityFqn={knowledgePage?.fullyQualifiedName ?? ''}
              entityType={EntityType.KNOWLEDGE_PAGE}>
              <BlockEditor
                content={editorSeed}
                editable={canEditDescription}
                ref={editorRef}
                showInlineAlert={false}
                onChange={handleContentOnChange}
              />
            </EntityAttachmentProvider>
          </>
        ),
      },
      {
        name: t('label.activity-feed-and-task-plural'),
        label: (
          <ActivityFeedTabLabel
            count={feedCount.totalCount}
            entityType={EntityType.KNOWLEDGE_PAGE}
            id={EntityTabs.ACTIVITY_FEED}
            isActive={activeTab === EntityTabs.ACTIVITY_FEED}
            name={t('label.activity-feed-and-task-plural')}
          />
        ),
        key: EntityTabs.ACTIVITY_FEED,
        children: (
          <ActivityFeedTab
            entityType={EntityType.KNOWLEDGE_PAGE}
            feedCount={feedCount}
            layoutType={ActivityFeedLayoutType.THREE_PANEL}
            owners={knowledgePage?.owners}
            onFeedUpdate={getEntityFeedCount}
            onUpdateEntityDetails={() => fetchKnowledgePage(fqn)}
          />
        ),
      },
      {
        name: t('label.custom-property-plural'),
        label: (
          <TabsLabel
            id={EntityTabs.CUSTOM_PROPERTIES}
            name={t('label.custom-property-plural')}
          />
        ),
        key: EntityTabs.CUSTOM_PROPERTIES,
        children: knowledgePage && (
          <CustomPropertyTable<EntityType.KNOWLEDGE_PAGE>
            entityDetails={knowledgePage}
            entityType={EntityType.KNOWLEDGE_PAGE}
            hasEditAccess={canEditCustomFields}
            hasPermission={canViewCustomFields}
            onEntityUpdate={updatePage}
          />
        ),
      },
    ];

    return items;
  }, [
    knowledgePage,
    editorSeed,
    feedCount,
    activeTab,
    canEditDisplayName,
    canEditDescription,
    canEditCustomFields,
    canViewCustomFields,
    displayName,
    fqn,
  ]);

  const isContentUnsaved = useMemo(
    () => KNOWLEDGE_PAGE_UN_SAVED_CHANGE_STATE.includes(contentChangeState),
    [contentChangeState]
  );

  useEffect(() => {
    // A route can change before its page fetch resolves. Saves for the previous
    // article must stop controlling the new route's badge during that gap.
    knowledgePageIdRef.current =
      knowledgePage?.fullyQualifiedName === fqn ? knowledgePage.id : undefined;
  }, [fqn, knowledgePage?.fullyQualifiedName, knowledgePage?.id]);

  useEffect(() => {
    if (tab) {
      setActiveTab(tab);
      setEditorSeed(editorTextRef.current);
    }
  }, [tab]);

  useEffect(() => {
    // Clear eagerly so a stale debounced save from the previous article cannot
    // match this ref and set SAVING state after we've already navigated away.
    knowledgePageIdRef.current = undefined;
    setContentChangeState(ContentChangeState.SAVED);
  }, [fqn]);

  useEffect(() => {
    if (hasViewPermission) {
      fetchKnowledgePage(fqn);
    }
  }, [fqn, hasViewPermission]);

  useEffect(() => {
    if (knowledgePage?.fullyQualifiedName) {
      fetchTaskCounts();
      fetchActivityCount();
    }
  }, [knowledgePage?.fullyQualifiedName]);

  useEffect(() => {
    const handleBeforeUnload = (event: BeforeUnloadEvent) => {
      if (isContentUnsaved) {
        event.preventDefault();
        event.returnValue = '';
      }
    };

    const handleBeforeNavigate = (event: PopStateEvent) => {
      if (isContentUnsaved) {
        const confirm = window.confirm(t('message.unsaved-change-in-page'));
        if (!confirm) {
          event.preventDefault();
          window.history.pushState(null, '', location.pathname);
        }
      }
    };

    window.addEventListener('beforeunload', handleBeforeUnload);
    window.addEventListener('popstate', handleBeforeNavigate);

    return () => {
      window.removeEventListener('beforeunload', handleBeforeUnload);
      window.removeEventListener('popstate', handleBeforeNavigate);
    };
  }, [isContentUnsaved, location.pathname]);

  const activeTabContent = useMemo(
    () => tabs?.find((t) => t?.key === activeTab)?.children ?? null,
    [tabs, activeTab]
  );

  useEffect(() => {
    const flushDrafts = () => {
      saveDraftContent.flush();
      saveDraftDisplayName.flush();
    };
    // A reload or tab close never unmounts, so the last 300ms of edits would
    // otherwise miss the draft stash and a stale draft gets synced on return.
    window.addEventListener('pagehide', flushDrafts);

    return () => {
      window.removeEventListener('pagehide', flushDrafts);
      flushDrafts();
    };
  }, [saveDraftContent, saveDraftDisplayName]);

  useEffect(() => {
    tagClassBase.setFilterClassification([]);

    return () => {
      tagClassBase.setFilterClassification([KNOWLEDGE_CENTER_CLASSIFICATION]);
    };
  }, []);

  const pageConfig = useMemo(() => {
    let rightPanel = null;
    if (
      isRightPanelOpen &&
      !isKnowledgePageFullWidthTab(activeTab) &&
      knowledgePage
    ) {
      rightPanel = (
        <GenericProvider
          data={knowledgePage}
          permissions={permissions}
          type={EntityType.KNOWLEDGE_PAGE as unknown as CustomizeEntityType}
          onUpdate={updatePage}>
          <KnowledgePageDetailRightPanel
            handleRelatedEntitiesUpdate={handleRelatedEntitiesUpdate}
            knowledgePage={knowledgePage}
            permissions={permissions}
            tags={tags}
            updatePageTag={updatePageTag}
            onExtractionStateChange={applyExtractionState}
          />
        </GenericProvider>
      );
    }

    return {
      activeTab,
      data: knowledgePage,
      feedCount: feedCount?.totalCount,
      handlers: {
        contentChangeState,
        onFollowChange: handleFollowChange,
        onSave: handleSave,
        onSetThreadLink: setThreadLink,
        onToggleDelete: handleToggleDelete,
        onUpdate: updatePage,
        onVoteChange: handleVoteChange,
      },
      isRightPanelOpen,
      onTabChange: handleTabChange,
      onToggleRightPanel,
      rightPanel,
      tabs,
      title: getKnowledgePageName(knowledgePage, t),
    };
  }, [
    knowledgePage,
    isRightPanelOpen,
    onToggleRightPanel,
    permissions,
    contentChangeState,
    activeTab,
    feedCount,
    tags,
    tabs,
    applyExtractionState,
  ]);

  useEffect(() => {
    onPageChange(pageConfig);
  }, [pageConfig, onPageChange]);

  if (isPermissionsLoading || isLoading) {
    return <KnowledgePageDetailSkeleton />;
  }

  if (!hasViewPermission) {
    return (
      <div className="tw:relative tw:flex-1 tw:h-full">
        <PermissionPlaceholder
          description={t('message.no-access-placeholder', {
            entity: t('label.view-entity', { entity: t('label.article') }),
          })}
          icon={<Lock />}
          title={t('label.access-denied')}
        />
      </div>
    );
  }

  if (!knowledgePage) {
    return (
      <div className="tw:relative tw:flex-1 tw:h-full">
        <NoDataPlaceholder
          icon={<Articles />}
          title={t('label.no-entity', { entity: t('label.article') })}
        />
      </div>
    );
  }

  return (
    <>
      <DomainMismatchAlert
        className="tw:mb-4"
        domains={knowledgePage.domains}
        entityId={knowledgePage.id}
      />
      {activeTabContent}
      {threadLink ? (
        <ActivityThreadPanel
          open={Boolean(threadLink)}
          threadLink={threadLink}
          onCancel={() => setThreadLink('')}
        />
      ) : null}
    </>
  );
};

export default KnowledgePageDetailComponent;
