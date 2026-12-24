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
  Avatar,
  Box,
  Button,
  ButtonUtility,
  Dropdown,
  Tabs,
} from '@openmetadata/ui-core-components';
import {
  Announcement02,
  ChevronDown,
  Collapse,
  Edit01,
  Expand,
  ImageBrush,
  Trash01,
  Version,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty, isEqual, toString } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import { ManageButtonItemLabel } from '../../../components/common/ManageButtonContentItem/ManageButtonContentItem.component';
import { EntityHeader } from '../../../components/Entity/EntityHeader/EntityHeader.component';
import { EntityStatusBadge } from '../../../components/Entity/EntityStatusBadge/EntityStatusBadge.component';
import { useLifecycleManageMenu } from '../../../components/Entity/EntityStatusBadge/useLifecycleManageMenu';
import Voting from '../../../components/Entity/Voting/Voting.component';
import { AssetsTabRef } from '../../../components/Glossary/GlossaryTerms/tabs/AssetsTabs.component';
import EntityNameModal from '../../../components/Modals/EntityNameModal/EntityNameModal.component';
import { FQN_SEPARATOR_CHAR } from '../../../constants/char.constants';
import { ERROR_MESSAGE, ROUTES } from '../../../constants/constants';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { EntityField } from '../../../constants/Feeds.constants';
import { LEARNING_PAGE_IDS } from '../../../constants/Learning.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { CreateDataProduct } from '../../../generated/api/domains/createDataProduct';
import { CreateDomain } from '../../../generated/api/domains/createDomain';
import { Domain } from '../../../generated/entity/domains/domain';
import { Operation } from '../../../generated/entity/policies/policy';
import { ChangeDescription } from '../../../generated/entity/type';
import { PageType } from '../../../generated/system/ui/page';
import { Style } from '../../../generated/type/tagLabel';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useCustomPages } from '../../../hooks/useCustomPages';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  hasLifecycleRequests,
  useLifecycleRequests,
} from '../../../hooks/useLifecycleRequests';
import { useMarketplaceStore } from '../../../hooks/useMarketplaceStore';
import { VotingDataProps } from '../../../interface/entity/vote.interface';
import { FeedCounts } from '../../../interface/feed.interface';
import {
  AnnouncementEntity,
  getActiveAnnouncements,
} from '../../../rest/announcementsAPI';
import {
  addDataProducts,
  patchDataProduct,
} from '../../../rest/dataProductAPI';
import { addDomains, patchDomains } from '../../../rest/domainAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { getIsErrorMatch } from '../../../utils/APIUtils';
import { createEntityWithCoverImage } from '../../../utils/CoverImageUploadUtils';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { hardDeleteEntity } from '../../../utils/DeleteWidget/DeleteWidgetUtils';
import domainClassBase from '../../../utils/Domain/DomainClassBase';
import {
  getQueryFilterForDataProducts,
  getQueryFilterForDomain,
  getQueryFilterToExcludeDomainTerms,
} from '../../../utils/DomainFilterUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityFeedLink } from '../../../utils/EntityPureUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getEntityVersionByField } from '../../../utils/EntityVersionUtilsPure';
import { getEntityVoteStatus } from '../../../utils/EntityVoteUtils';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import {
  setCreateEntityFieldError,
  submitAndClose,
} from '../../../utils/FormDrawerUtils';
import Fqn from '../../../utils/Fqn';
import { getEntityAvatarProps } from '../../../utils/IconUtils';
import {
  getDomainDetailsPath,
  getDomainPath,
  getDomainVersionsPath,
} from '../../../utils/RouterUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import {
  escapeESReservedCharacters,
  getDecodedFqn,
  getEncodedFqn,
} from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { withActivityFeed } from '../../AppRouter/withActivityFeed';
import AnnouncementsWidgetV3Body from '../../common/AnnouncementsWidget/AnnouncementsWidgetV3Body.component';
import { useFormDrawerWithHook } from '../../common/atoms/drawer/useFormDrawer';
import { CoverImage } from '../../common/CoverImage/CoverImage.component';
import DeleteModal from '../../common/DeleteModal/DeleteModal';
import AnnouncementDrawer from '../../common/EntityPageInfos/AnnouncementDrawer/AnnouncementDrawer';
import {
  ManageMenu,
  ManageMenuItem,
} from '../../common/EntityPageInfos/ManageButton/ManageMenu';
import HeaderBreadcrumb from '../../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { DEFAULT_DOMAIN_ICON } from '../../common/IconPicker/IconPicker.constants';
import Loader from '../../common/Loader/Loader';
import { GenericProvider } from '../../Customization/GenericProvider/GenericProvider';
import { AssetSelectionDrawer } from '../../DataAssets/AssetsSelectionModal/AssetSelectionDrawer';
import { StatItem } from '../../DataAssets/DataAssetsHeader/StatItem.component';
import { EntityDetailsObjectInterface } from '../../Explore/ExplorePage.interface';
import { LearningIcon } from '../../Learning/LearningIcon/LearningIcon.component';
import IconColorModal from '../../Modals/IconColorModal/IconColorModal';
import ChangeRequestsIndicator from '../../PendingChanges/ChangeRequestsIndicator.component';
import AddDomainForm, {
  DOMAIN_FORM_DEFAULTS,
  transformDomainFormData,
} from '../AddDomainForm/AddDomainForm.component';
import { DomainFormValues } from '../AddDomainForm/AddDomainForm.interface';
import '../domain.less';
import { DomainFormType } from '../DomainPage.interface';
import { DataProductsTabRef } from '../DomainTabs/DataProductsTab/DataProductsTab.interface';
import { DomainDetailsProps } from './DomainDetails.interface';

const DomainDetails = ({
  domain,
  onUpdate,
  onDelete,
  onUpdateVote,
  isVersionsView = false,
  isFollowing,
  isFollowingLoading,
  handleFollowingClick,
  activeTab: activeTabOverride,
  onActiveTabChange,
  domainFqnOverride,
  onNavigate,
  refreshDomains,
  onRefresh,
  isTreeView = false,
}: DomainDetailsProps) => {
  const { t } = useTranslation();
  const { isMarketplace } = useMarketplaceStore();
  const location = useLocation();
  const fromMarketplace =
    (location.state as { fromMarketplace?: boolean } | null)?.fromMarketplace ??
    false;
  // `permissions` here is the resource-level UIPermission map from the app-wide
  // PermissionProvider context — kept only for the `permissions.dataProduct.Create` check
  // below (whether the current user may create ANY DataProduct at all, unrelated to this
  // domain's own entity permissions). Per the Task 8 brief's "Create flows" carve-out,
  // resource-level create checks via usePermissionProvider().permissions stay unchanged.
  const { permissions } = usePermissionProvider();
  const routeParams = useParams<{
    fqn?: string;
    tab?: string;
    version?: string;
  }>();
  const reactNavigate = useNavigate();
  const navigate = useCallback(
    (path: string) => {
      if (onNavigate) {
        onNavigate(path);
      } else {
        reactNavigate(path);
      }
    },
    [onNavigate, reactNavigate]
  );
  const domainFqn = useMemo(
    () =>
      domainFqnOverride ??
      domain.fullyQualifiedName ??
      (routeParams.fqn ? getDecodedFqn(routeParams.fqn) : ''),
    [domainFqnOverride, domain.fullyQualifiedName, routeParams.fqn]
  );
  const { version } = routeParams;
  const { currentUser } = useApplicationStore();

  const assetTabRef = useRef<AssetsTabRef>(null);
  const dataProductsTabRef = useRef<DataProductsTabRef>(null);

  // Single useEntityPermissions call, by id — mirrors MlModelDetail.component.tsx (Task 7C):
  // no genuine ordering cycle here, `domain` (and therefore `domain.id`) is already available
  // on first render via props. No `deleted` option: the generated `Domain` type carries no
  // top-level `deleted` field (confirmed via generated/entity/domains/domain.ts — domains
  // aren't soft-deletable), and the old component never referenced one either, so there is
  // nothing to gate edit flags on. `domainPermission` keeps its original name (aliased from
  // the hook's `permissions`) purely to minimize the diff against the rest of this file, which
  // still consumes it as a raw OperationPermission (passed through GenericProvider unchanged,
  // and read locally by domainClassBase.getDomainDetailPageTabs — out of this batch's scope).
  const {
    permissions: domainPermission,
    error: domainPermissionError,
    can,
    canEditAll: editAllPermission,
    canEditDisplayName: editDisplayNamePermission,
    canCreate: createPermission,
    canDelete: deletePermission,
  } = useEntityPermissions(ResourceEntity.DOMAIN, { id: domain.id });

  useEffect(() => {
    if (domainPermissionError) {
      // Preserved verbatim: the old fetchDomainPermission catch called
      // showErrorToast(error as AxiosError) with no message/entity interpolation — the same
      // distinctive bare-error-object shape documented for APICollectionPage.tsx (Task 7C,
      // File 3), not the majority `server.fetch-entity-permissions-error` pattern.
      showErrorToast(domainPermissionError as AxiosError);
    }
  }, [domainPermissionError]);

  // Sub-domain drawer implementation
  const subDomainForm = useForm<DomainFormValues>({
    defaultValues: DOMAIN_FORM_DEFAULTS,
  });
  const [isSubDomainLoading, setIsSubDomainLoading] = useState(false);

  // Data product drawer implementation
  const dataProductForm = useForm<DomainFormValues>({
    defaultValues: DOMAIN_FORM_DEFAULTS,
  });
  const [isDataProductLoading, setIsDataProductLoading] = useState(false);

  const [showActions, setShowActions] = useState(false);
  const [isDelete, setIsDelete] = useState<boolean>(false);
  const [isDeleting, setIsDeleting] = useState<boolean>(false);
  const [isNameEditing, setIsNameEditing] = useState<boolean>(false);
  const [isStyleEditing, setIsStyleEditing] = useState(false);
  const [previewAsset, setPreviewAsset] =
    useState<EntityDetailsObjectInterface>();
  const [assetCount, setAssetCount] = useState<number>(0);
  const [dataProductsCount, setDataProductsCount] = useState<number>(0);
  const [subDomainsCount, setSubDomainsCount] = useState<number>(0);
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const [isAnnouncementDrawerOpen, setIsAnnouncementDrawerOpen] =
    useState<boolean>(false);
  const [activeAnnouncements, setActiveAnnouncements] = useState<
    AnnouncementEntity[]
  >([]);
  const encodedFqn = getEncodedFqn(
    escapeESReservedCharacters(domain.fullyQualifiedName)
  );
  const urlEncodedFqn = getEncodedFqn(domain.fullyQualifiedName ?? '');
  const { customizedPage, isLoading } = useCustomPages(PageType.Domain);
  // Explicit selection (tree-view override or URL); undefined on the landing URL.
  const selectedTab = (activeTabOverride ?? routeParams.tab) as
    | EntityTabs
    | undefined;
  const [isTabExpanded, setIsTabExpanded] = useState(false);
  const isSubDomain = useMemo(() => !isEmpty(domain.parent), [domain]);

  const queryFilter = useMemo(() => {
    return getQueryFilterForDomain(domainFqn);
  }, [domainFqn]);

  const isOwner = useMemo(
    () => domain.owners?.some((owner) => isEqual(owner.id, currentUser?.id)),
    [domain, currentUser]
  );

  const fetchDomainAssets = async () => {
    if (domainFqn && !isVersionsView) {
      try {
        const res = await searchQuery({
          query: '',
          pageNumber: 0,
          pageSize: 0,
          queryFilter,
          searchIndex: SearchIndex.ALL,
          filters: '',
        });

        const totalCount = res?.hits?.total.value ?? 0;
        setAssetCount(totalCount);
      } catch (error) {
        setAssetCount(0);
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.asset-plural-lowercase'),
          })
        );
      }
    }
  };

  const fetchDataProducts = useCallback(async () => {
    if (!isVersionsView) {
      try {
        const res = await searchQuery({
          query: '',
          pageNumber: 1,
          pageSize: 0,
          queryFilter: getQueryFilterForDataProducts(domainFqn),
          searchIndex: SearchIndex.DATA_PRODUCT,
        });

        setDataProductsCount(res.hits.total.value ?? 0);
      } catch (error) {
        setDataProductsCount(0);
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.data-product-lowercase'),
          })
        );
      }
    }
  }, [isVersionsView, domainFqn, t]);

  const fetchSubDomainsCount = useCallback(async () => {
    if (!isVersionsView) {
      try {
        const res = await searchQuery({
          query: '',
          pageNumber: 1,
          pageSize: 0,
          queryFilter: getTermQuery({
            'parent.fullyQualifiedName.keyword':
              domain.fullyQualifiedName ?? '',
          }),
          searchIndex: SearchIndex.DOMAIN,
          trackTotalHits: true,
        });

        const totalCount = res.hits.total.value ?? 0;
        setSubDomainsCount(totalCount);
      } catch (error) {
        setSubDomainsCount(0);
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.sub-domain-lowercase'),
          })
        );
      }
    }
  }, [isVersionsView, encodedFqn]);

  const handleTabChange = (activeKey: string) => {
    if (activeKey === EntityTabs.ASSETS) {
      // refresh domain count when assets tab is selected
      fetchDomainAssets();
    }
    // eslint-disable-next-line @typescript-eslint/no-use-before-define -- derived below from `tabs`
    if (activeKey !== activeTab) {
      if (onActiveTabChange) {
        onActiveTabChange(activeKey as EntityTabs);
      } else if (domainFqn) {
        navigate(getDomainDetailsPath(domainFqn, activeKey));
      }
    }
  };

  const onDeleteSubDomain = () => {
    fetchSubDomainsCount();
    refreshDomains?.();
  };

  const handleDomainDelete = useCallback(async () => {
    setIsDeleting(true);
    const isSuccess = await hardDeleteEntity(
      getEntityName(domain),
      domain.id,
      EntityType.DOMAIN
    );
    if (isSuccess) {
      onDelete(domain.id);
    }
    setIsDelete(false);
    setIsDeleting(false);
  }, [domain, onDelete]);

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    getFeedCounts(
      EntityType.DOMAIN,
      domain.fullyQualifiedName ?? '',
      handleFeedCount
    );
  };

  const fetchTaskCounts = useCallback(() => {
    const fqn = domain.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityTaskCountsInto(fqn, setFeedCount);
    }
  }, [domain.fullyQualifiedName]);

  const fetchActivityCount = useCallback(() => {
    const fqn = domain.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityActivityCountInto(EntityType.DOMAIN, fqn, setFeedCount);
    }
  }, [domain.fullyQualifiedName]);

  const handleDataProductSubmit = useCallback(
    async (data: DomainFormValues) => {
      const formData = transformDomainFormData(
        data,
        DomainFormType.DATA_PRODUCT,
        domain
      ) as CreateDataProduct;
      formData.domains = [domain.fullyQualifiedName ?? ''];
      setIsDataProductLoading(true);
      try {
        await createEntityWithCoverImage({
          formData,
          entityType: EntityType.DATA_PRODUCT,
          entityLabel: t('label.data-product'),
          entityPluralLabel: 'data-products',
          createEntity: addDataProducts,
          patchEntity: patchDataProduct,
          onSuccess: () => {
            dataProductForm.reset();
          },
          t,
          suppressErrorToast: true,
        });
      } catch (error) {
        setCreateEntityFieldError(
          error,
          dataProductForm,
          'name',
          t('message.entity-with-name-already-exists', {
            entity: t('label.data-product'),
          }),
          t('server.add-entity-error', {
            entity: t('label.data-product').toLowerCase(),
          })
        );

        throw error;
      } finally {
        setIsDataProductLoading(false);
      }
    },
    [domain, dataProductForm, t]
  );

  const onDataProductCreateSuccess = useCallback(() => {
    fetchDataProducts();
    dataProductsTabRef.current?.refreshDataProducts();
    handleTabChange(EntityTabs.DATA_PRODUCTS);
    onUpdate?.(domain);
  }, [fetchDataProducts, handleTabChange, onUpdate, domain]);

  const {
    formDrawer: dataProductDrawer,
    openDrawer: openDataProductDrawer,
    closeDrawer: closeDataProductDrawer,
  } = useFormDrawerWithHook<DomainFormValues>({
    title: t('label.add-entity', { entity: t('label.data-product') }),
    width: 670,
    closeOnEscape: false,
    className: 'tw:z-[20]',
    hookForm: dataProductForm,
    form: (
      <AddDomainForm
        isFormInDialog
        form={dataProductForm}
        loading={isDataProductLoading}
        parentDomain={domain}
        type={DomainFormType.DATA_PRODUCT}
        onCancel={() => {
          // No-op: Drawer close and form reset handled by useFormDrawerWithHook
        }}
        onSubmit={(data: DomainFormValues): Promise<void> =>
          submitAndClose(
            data,
            handleDataProductSubmit,
            closeDataProductDrawer,
            onDataProductCreateSuccess
          )
        }
      />
    ),
    onSubmit: (data: DomainFormValues): Promise<void> =>
      submitAndClose(
        data,
        handleDataProductSubmit,
        closeDataProductDrawer,
        onDataProductCreateSuccess
      ),
    loading: isDataProductLoading,
  });

  const breadcrumbItems = useMemo(() => {
    const marketplaceRoot: { label: string; href?: string }[] = isMarketplace
      ? [{ label: t('label.data-marketplace'), href: ROUTES.DATA_MARKETPLACE }]
      : [];

    const rootCrumb: { label: string; href?: string } = fromMarketplace
      ? { label: t('label.data-marketplace'), href: ROUTES.DATA_MARKETPLACE }
      : { label: t('label.domain-plural'), href: getDomainPath() };

    if (!domainFqn) {
      return [...marketplaceRoot, rootCrumb];
    }

    const arr = Fqn.split(domainFqn);
    const dataFQN: Array<string> = [];

    return [
      ...marketplaceRoot,
      rootCrumb,
      ...arr.map((d) => {
        dataFQN.push(d);

        return {
          label: d,
          href: getDomainPath(dataFQN.join(FQN_SEPARATOR_CHAR)),
        };
      }),
    ];
  }, [domainFqn, isMarketplace, fromMarketplace, t]);

  // Asset selection drawer state
  const [isAssetDrawerOpen, setIsAssetDrawerOpen] = useState(false);

  const openAssetDrawer = useCallback(() => {
    setIsAssetDrawerOpen(true);
  }, []);

  const closeAssetDrawer = useCallback(() => {
    setIsAssetDrawerOpen(false);
  }, []);

  const fetchActiveAnnouncement = async () => {
    try {
      const announcements = await getActiveAnnouncements(
        getEntityFeedLink(EntityType.DOMAIN, domain.fullyQualifiedName ?? '')
      );
      setActiveAnnouncements(announcements.data ?? []);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleOpenAnnouncementDrawer = () => {
    setIsAnnouncementDrawerOpen(true);
  };

  const handleCloseAnnouncementDrawer = () => {
    setIsAnnouncementDrawerOpen(false);
    fetchActiveAnnouncement();
  };

  const [name, displayName] = useMemo(() => {
    if (isVersionsView) {
      const updatedName = getEntityVersionByField(
        domain.changeDescription as ChangeDescription,
        EntityField.NAME,
        domain.name
      );
      const updatedDisplayName = getEntityVersionByField(
        domain.changeDescription as ChangeDescription,
        EntityField.DISPLAYNAME,
        domain.displayName
      );

      return [updatedName, updatedDisplayName];
    } else {
      return [domain.name, domain.displayName];
    }
  }, [domain, isVersionsView]);

  const handleSubDomainSubmit = useCallback(
    async (data: DomainFormValues) => {
      const formData = transformDomainFormData(
        data,
        DomainFormType.SUBDOMAIN
      ) as CreateDomain;
      formData.parent = domain.fullyQualifiedName;
      setIsSubDomainLoading(true);
      try {
        await createEntityWithCoverImage({
          formData,
          entityType: EntityType.DOMAIN,
          entityLabel: t('label.sub-domain'),
          entityPluralLabel: 'sub-domains',
          createEntity: addDomains,
          patchEntity: patchDomains,
          onSuccess: () => {
            subDomainForm.reset();
          },
          t,
          suppressErrorToast: true,
        });
      } catch (error) {
        setCreateEntityFieldError(
          error,
          subDomainForm,
          'name',
          t('message.entity-with-name-already-exists', {
            entity: t('label.sub-domain'),
          }),
          t('server.add-entity-error', {
            entity: t('label.sub-domain').toLowerCase(),
          })
        );

        throw error;
      } finally {
        setIsSubDomainLoading(false);
      }
    },
    [domain.fullyQualifiedName, subDomainForm, t]
  );

  const onSubDomainCreateSuccess = useCallback(() => {
    fetchSubDomainsCount();
    refreshDomains?.();
    handleTabChange(EntityTabs.SUBDOMAINS);
  }, [fetchSubDomainsCount, refreshDomains, handleTabChange]);

  const {
    formDrawer: subDomainDrawer,
    openDrawer: openSubDomainDrawer,
    closeDrawer: closeSubDomainDrawer,
  } = useFormDrawerWithHook<DomainFormValues>({
    title: t('label.add-entity', { entity: t('label.sub-domain') }),
    width: 670,
    closeOnEscape: false,
    className: 'tw:z-[20]',
    hookForm: subDomainForm,
    form: (
      <AddDomainForm
        isFormInDialog
        form={subDomainForm}
        loading={isSubDomainLoading}
        type={DomainFormType.SUBDOMAIN}
        onCancel={() => {
          // No-op: Drawer close and form reset handled by useFormDrawerWithHook
        }}
        onSubmit={(data: DomainFormValues): Promise<void> =>
          submitAndClose(
            data,
            handleSubDomainSubmit,
            closeSubDomainDrawer,
            onSubDomainCreateSuccess
          )
        }
      />
    ),
    onSubmit: (data: DomainFormValues): Promise<void> =>
      submitAndClose(
        data,
        handleSubDomainSubmit,
        closeSubDomainDrawer,
        onSubDomainCreateSuccess
      ),
    loading: isSubDomainLoading,
  });

  const voteStatus = useMemo(
    () => getEntityVoteStatus(currentUser?.id ?? '', domain.votes),
    [domain.votes, currentUser?.id]
  );

  const handleVoteChange = useCallback(
    async (data: VotingDataProps) => {
      await onUpdateVote?.(data, domain.id);
    },
    [onUpdateVote, domain.id]
  );

  // Wrapped in an IIFE so the permission-driven ternaries are scoped to
  // their own function for cyclomatic-complexity purposes.
  const addButtonContent = (() => [
    ...(createPermission
      ? [
          {
            label: t('label.asset-plural'),
            key: '1',
            onClick: openAssetDrawer,
          },
          {
            label: t('label.sub-domain-plural'),
            key: '2',
            onClick: openSubDomainDrawer,
          },
        ]
      : []),
    ...(isOwner || permissions.dataProduct.Create
      ? [
          {
            label: t('label.data-product-plural'),
            key: '3',
            onClick: openDataProductDrawer,
          },
        ]
      : []),
  ])();

  const addSubDomain = useCallback(
    async (formData: CreateDomain) => {
      const data = {
        ...formData,
        parent: domain.fullyQualifiedName,
      };

      try {
        await addDomains(data as CreateDomain);
        fetchSubDomainsCount();
      } catch (error) {
        showErrorToast(
          getIsErrorMatch(error as AxiosError, ERROR_MESSAGE.alreadyExist)
            ? t('server.entity-already-exist', {
                entity: t('label.sub-domain'),
                entityPlural: t('label.sub-domain-lowercase-plural'),
                name: data.name,
              })
            : (error as AxiosError),
          t('server.add-entity-error', {
            entity: t('label.sub-domain-lowercase'),
          })
        );

        throw error; // Re-throw to reject the promise
      } finally {
        closeSubDomainDrawer();
      }
    },
    [domain, fetchSubDomainsCount]
  );

  const handleVersionClick = async () => {
    if (!domainFqn) {
      return;
    }
    const path = isVersionsView
      ? getDomainPath(domainFqn)
      : getDomainVersionsPath(domainFqn, toString(domain.version));

    navigate(path);
  };

  const onAddDataProduct = useCallback(() => {
    openDataProductDrawer();
  }, [openDataProductDrawer]);

  const onNameSave = async (obj: { name: string; displayName?: string }) => {
    const { name: newName, displayName } = obj;

    const updatedDetails = {
      ...domain,
      displayName: displayName?.trim(),
      name: newName?.trim(),
    };

    try {
      await onUpdate(updatedDetails);
      setIsNameEditing(false);

      // If name changed, navigate to the new URL
      if (newName && newName.trim() !== domain.name) {
        const newFqn = domain.parent
          ? `${domain.parent.fullyQualifiedName}.${newName.trim()}`
          : newName.trim();
        // eslint-disable-next-line @typescript-eslint/no-use-before-define -- derived below from `tabs`
        navigate(getDomainDetailsPath(newFqn, activeTab));
      }
    } catch {
      setIsNameEditing(false);
    }
  };

  const onStyleSave = async (data: Style) => {
    const style: Style = {
      // if color/iconURL is empty or undefined send undefined
      color: data.color ?? undefined,
      iconURL: data.iconURL ?? undefined,
    };
    const updatedDetails = {
      ...domain,
      style,
    };

    await onUpdate(updatedDetails);
    setIsStyleEditing(false);
  };

  const handleAssetClick = useCallback(
    (asset?: EntityDetailsObjectInterface) => {
      setPreviewAsset(asset);
    },
    []
  );

  const lifecycleRequests = useLifecycleRequests({
    entityType: EntityType.DOMAIN,
    entityId: domain.id,
    entityFqn: domain.fullyQualifiedName,
    entityStatus: domain.entityStatus,
    canRequest: can(Operation.CreateTask) && !isVersionsView,
    openTaskCount: feedCount.openTaskCount,
  });
  const lifecycleMenu = useLifecycleManageMenu(
    domain.entityStatus,
    lifecycleRequests,
    () => setShowActions(false),
    getEntityName(domain)
  );

  // Wrapped in an IIFE so the permission-driven ternaries are scoped to
  // their own function for cyclomatic-complexity purposes.
  const manageButtonContent: ManageMenuItem[] = (() => [
    ...(editAllPermission
      ? ([
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.announcement-action-description')}
                icon={Announcement02}
                id="announcement-button"
                name={t('label.announcement-plural')}
              />
            ),
            key: 'announcement-button',
            onClick: (e) => {
              e.domEvent.stopPropagation();
              handleOpenAnnouncementDrawer();
              setShowActions(false);
            },
          },
        ] as ManageMenuItem[])
      : []),
    ...(editDisplayNamePermission
      ? ([
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.rename-entity', {
                  entity: t('label.domain'),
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
    ...(editAllPermission
      ? ([
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.edit-entity-style-description', {
                  entity: t('label.domain'),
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
        ] as ManageMenuItem[])
      : []),
    ...(deletePermission
      ? ([
          {
            label: (
              <ManageButtonItemLabel
                description={t(
                  'message.delete-entity-type-action-description',
                  {
                    entityType: t('label.domain'),
                  }
                )}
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
    ...lifecycleMenu.items,
  ])();

  const tabs = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const tabs = domainClassBase.getDomainDetailPageTabs({
      domain,
      isVersionsView,
      domainPermission,
      subDomainsCount,
      dataProductsCount,
      assetCount,
      activeTab: selectedTab,
      onAddDataProduct,
      queryFilter,
      assetTabRef,
      dataProductsTabRef,
      previewAsset,
      setPreviewAsset,
      setAssetModalVisible: openAssetDrawer,
      handleAssetClick,
      handleAssetSave: () => {
        fetchDomainAssets();
        assetTabRef.current?.refreshAssets();
        // eslint-disable-next-line @typescript-eslint/no-use-before-define -- derived below from `tabs`
        activeTab !== EntityTabs.ASSETS && handleTabChange(EntityTabs.ASSETS);
      },
      setShowAddSubDomainModal: openSubDomainDrawer,
      onAddSubDomain: addSubDomain,
      onDeleteSubDomain: onDeleteSubDomain,
      showAddSubDomainModal: false,
      labelMap: tabLabelMap,
      feedCount,
      onFeedUpdate: getEntityFeedCount,
      onUpdateEntityDetails: onRefresh,
      onUpdateFeedCount: handleFeedCount,
    });

    return getDetailsTabWithNewLabel(
      tabs,
      customizedPage?.tabs,
      EntityTabs.DOCUMENTATION
    );
  }, [
    domain,
    domainPermission,
    previewAsset,
    handleAssetClick,
    assetCount,
    dataProductsCount,
    selectedTab,
    subDomainsCount,
    queryFilter,
    customizedPage?.tabs,
    feedCount,
    handleFeedCount,
    openAssetDrawer,
    fetchDomainAssets,
    handleTabChange,
    onRefresh,
  ]);

  // Resolve to the first rendered tab when the selection is absent/not rendered.
  const activeTab = getRenderedActiveTab(
    tabs,
    selectedTab,
    EntityTabs.DOCUMENTATION
  );

  useEffect(() => {
    fetchDomainAssets();
    fetchDataProducts();
    fetchTaskCounts();
    fetchActivityCount();
    fetchActiveAnnouncement();
  }, [domain.fullyQualifiedName]);

  useEffect(() => {
    fetchSubDomainsCount();
  }, [domainFqn, fetchSubDomainsCount]);

  const iconData = useMemo(() => {
    return (
      <Avatar
        size={isTreeView ? 'md' : '2xl'}
        {...getEntityAvatarProps({ ...domain, entityType: 'domain' })}
      />
    );
  }, [domain, isSubDomain, isTreeView]);

  const toggleTabExpanded = () => {
    setIsTabExpanded(!isTabExpanded);
  };

  const isExpandViewSupported = useMemo(
    () => checkIfExpandViewSupported(tabs[0], activeTab, PageType.Domain),
    [tabs[0], activeTab]
  );

  // A domain's lifecycle stage reads next to its name, as a data product's does; a lifecycle
  // playbook that takes requests shows it even where the domain runs no approval workflow.
  const statusBadge =
    (entityUtilClassBase.shouldShowEntityStatus(EntityType.DOMAIN) ||
      hasLifecycleRequests(lifecycleRequests)) &&
    domain.entityStatus ? (
      // ml-2 restores the 12px gap after the copy/learning group's 4px.
      <Box className="tw:ml-2">
        <EntityStatusBadge
          entityId={domain.id}
          entityType={EntityType.DOMAIN}
          fqn={domain.fullyQualifiedName}
          requestTaskId={lifecycleRequests.pending?.taskId}
          requestedStage={lifecycleRequests.pending?.stage}
          showDivider={false}
          status={domain.entityStatus}
        />
      </Box>
    ) : null;

  if (isLoading) {
    return <Loader />;
  }

  // Wrapped in an IIFE so the conditional rendering below is scoped to its
  // own function for cyclomatic-complexity purposes.
  const content = (() => (
    <>
      <Box
        className="domain-details tw:gap-1.5"
        data-testid="domain-details"
        direction="col">
        {!isTreeView && (
          <CoverImage
            imageUrl={domain.style?.coverImage?.url}
            position={{ y: domain.style?.coverImage?.position }}
          />
        )}
        <Box
          align="center"
          className="entity-header tw:mx-5 tw:gap-y-3"
          justify="between"
          wrap="wrap">
          <div className="tw:min-w-0 tw:max-w-full tw:lg:max-w-[60%]">
            <EntityHeader
              breadcrumb={[]}
              entityData={{ ...domain, displayName, name }}
              entityType={EntityType.DOMAIN}
              entityUrl={`${globalThis.location.origin}/domain/${urlEncodedFqn}`}
              handleFollowingClick={handleFollowingClick}
              icon={iconData}
              isFollowing={isFollowing}
              isFollowingLoading={isFollowingLoading}
              serviceName=""
              suffix={
                <>
                  {!isTreeView && (
                    <LearningIcon pageId={LEARNING_PAGE_IDS.DOMAIN} />
                  )}
                  {statusBadge}
                </>
              }
              titleColor={domain.style?.color}
            />
          </div>
          {
            // Wrapped in an IIFE so the conditional rendering below is scoped
            // to its own function for cyclomatic-complexity purposes.
            (() => (
              <Box
                align="center"
                className="domain-header-action-container tw:pb-1 tw:shrink-0 tw:max-w-full"
                gap={3}
                justify="end"
                wrap="wrap">
                {!isVersionsView && addButtonContent.length > 0 && (
                  <Dropdown.Root>
                    <Button
                      data-testid="domain-details-add-button"
                      iconTrailing={ChevronDown}
                      size="sm">
                      {t('label.add')}
                    </Button>
                    <Dropdown.Popover className="tw:w-auto">
                      <Dropdown.Menu
                        aria-label={t('label.add')}
                        data-testid="domain-details-add-button-menu"
                        selectionMode="none">
                        {addButtonContent.map((item) => (
                          <Dropdown.Item
                            id={item.key}
                            key={item.key}
                            onAction={item.onClick}>
                            {item.label}
                          </Dropdown.Item>
                        ))}
                      </Dropdown.Menu>
                    </Dropdown.Popover>
                  </Dropdown.Root>
                )}

                {!isVersionsView && (
                  <ChangeRequestsIndicator
                    entityId={domain.id}
                    entityType={EntityType.DOMAIN}
                  />
                )}

                <Box align="center" gap={4}>
                  {onUpdateVote && (
                    <Voting
                      voteStatus={voteStatus}
                      votes={domain.votes}
                      onUpdateVote={handleVoteChange}
                    />
                  )}

                  {domain?.version && (
                    <StatItem
                      count={toString(domain.version)}
                      icon={Version}
                      isActive={Boolean(version)}
                      testId="version-button"
                      tooltip={t(
                        `label.${
                          isVersionsView
                            ? 'exit-version-history'
                            : 'version-plural-history'
                        }`
                      )}
                      onClick={handleVersionClick}
                    />
                  )}

                  {!isVersionsView && manageButtonContent.length > 0 && (
                    <ManageMenu
                      isOpen={showActions}
                      items={manageButtonContent}
                      label={t('label.manage-entity', {
                        entity: t('label.domain'),
                      })}
                      triggerClassName="m-l-xs"
                      onOpenChange={setShowActions}
                    />
                  )}
                </Box>
              </Box>
            ))()
          }
        </Box>

        <AnnouncementsWidgetV3Body
          announcements={activeAnnouncements}
          className="tw:mx-5 tw:mt-3"
          testId="entity-header-announcements"
          onItemClick={handleOpenAnnouncementDrawer}
        />

        <GenericProvider<Domain>
          newTagsUI
          activeTab={activeTab}
          customizedPage={customizedPage}
          data={domain}
          isTabExpanded={isTabExpanded}
          isVersionView={isVersionsView}
          permissions={domainPermission}
          type={EntityType.DOMAIN}
          onUpdate={onUpdate}>
          <div className="domain-details-page-tabs tw:w-full">
            <div className={isTreeView ? 'tw:p-0' : 'tw:p-5'}>
              <Tabs
                className="tw:gap-3"
                data-testid="tabs"
                selectedKey={getRenderedActiveTab(tabs, activeTab)}
                onSelectionChange={(key) => handleTabChange(String(key))}>
                <Tabs.List
                  actions={
                    isExpandViewSupported && (
                      <ButtonUtility
                        data-testid="tab-expand-button"
                        icon={isTabExpanded ? Collapse : Expand}
                        size="lg"
                        tooltip={
                          isTabExpanded
                            ? t('label.collapse')
                            : t('label.expand')
                        }
                        onClick={toggleTabExpanded}
                      />
                    )
                  }
                  size="sm"
                  type="underline"
                  variant="card">
                  {tabs.map(({ key, label }) => (
                    <Tabs.Item id={key} key={key}>
                      {label}
                    </Tabs.Item>
                  ))}
                </Tabs.List>
                {tabs.map(({ key, children }) => (
                  <Tabs.Panel id={key} key={key}>
                    {children}
                  </Tabs.Panel>
                ))}
              </Tabs>
            </div>
          </div>
        </GenericProvider>
      </Box>

      {dataProductDrawer}
      <AssetSelectionDrawer
        entityFqn={domainFqn}
        open={isAssetDrawerOpen}
        queryFilter={getQueryFilterToExcludeDomainTerms(domainFqn)}
        type={AssetsOfEntity.DOMAIN}
        onCancel={closeAssetDrawer}
        onSave={() => {
          fetchDomainAssets();
          assetTabRef.current?.refreshAssets();
          activeTab !== EntityTabs.ASSETS && handleTabChange(EntityTabs.ASSETS);
        }}
      />

      {domain && (
        <DeleteModal
          entityTitle={getEntityName(domain)}
          isDeleting={isDeleting}
          message={t('message.permanently-delete-common-message', {
            entity: getEntityName(domain)?.toLowerCase?.() ?? '',
          })}
          open={isDelete}
          onCancel={() => {
            setIsDelete(false);
          }}
          onDelete={handleDomainDelete}
        />
      )}
      <EntityNameModal<Domain>
        allowRename
        entity={domain}
        title={t('label.edit-entity', {
          entity: t('label.name'),
        })}
        visible={isNameEditing}
        onCancel={() => setIsNameEditing(false)}
        onSave={onNameSave}
      />
      <IconColorModal
        defaultIcon={DEFAULT_DOMAIN_ICON}
        open={isStyleEditing}
        style={domain.style}
        onCancel={() => setIsStyleEditing(false)}
        onSubmit={onStyleSave}
      />
      {subDomainDrawer}

      <AnnouncementDrawer
        createPermission={editAllPermission}
        entityFQN={domain.fullyQualifiedName ?? ''}
        entityType={EntityType.DOMAIN}
        open={isAnnouncementDrawerOpen}
        onClose={handleCloseAnnouncementDrawer}
      />
    </>
  ))();

  return (
    <>
      {lifecycleMenu.modals}
      <HeaderBreadcrumb items={breadcrumbItems} />
      <div
        className={classNames('domain-page-container', {
          'domain-tree-view-variant': isTreeView,
        })}>
        {content}
      </div>
    </>
  );
};

export default withActivityFeed(DomainDetails);
