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

import {
  Badge,
  Box,
  Button,
  NavList,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Grid01,
  Plus,
  Star01,
  Tag01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isUndefined } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import ClassificationDetails from '../../components/Classifications/ClassificationDetails/ClassificationDetails';
import { ClassificationDetailsRef } from '../../components/Classifications/ClassificationDetails/ClassificationDetails.interface';
import DeleteModal from '../../components/common/DeleteModal/DeleteModal';
import FeaturesPlaceholder from '../../components/common/EmptyPlaceholder/FeaturesPlaceholder';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../components/common/Loader/Loader';
import ResizableLeftPanels from '../../components/common/ResizablePanels/ResizableLeftPanels';
import TagsLeftPanelSkeleton from '../../components/common/Skeleton/Tags/TagsLeftPanelSkeleton.component';
import { HTTP_STATUS_CODE } from '../../constants/Auth.constants';
import { TIER_CATEGORY } from '../../constants/constants';
import { LEARNING_PAGE_IDS } from '../../constants/Learning.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { TabSpecificField } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { CreateClassification } from '../../generated/api/classification/createClassification';
import { CreateTag } from '../../generated/api/classification/createTag';
import { ProviderType } from '../../generated/entity/bot';
import { Classification } from '../../generated/entity/classification/classification';
import { Tag } from '../../generated/entity/classification/tag';
import { Operation } from '../../generated/entity/policies/accessControl/rule';
import { EntityReference } from '../../generated/entity/type';
import { withPageLayout } from '../../hoc/withPageLayout';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import {
  createClassification,
  createTag,
  deleteTag,
  getAllClassifications,
  getClassificationByName,
  patchClassification,
  patchTag,
} from '../../rest/tagAPI';
import { getEntityName } from '../../utils/EntityNameUtils';
import { checkPermission } from '../../utils/PermissionsUtils';
import { getTagPath } from '../../utils/RouterUtils';
import { getErrorText } from '../../utils/StringUtils';
import tagClassBase from '../../utils/TagClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import ClassificationFormDrawer from './ClassificationFormDrawer';
import TagFormDrawer from './TagFormDrawer';
import {
  DeleteTagsType,
  TagFormValues,
  TAG_FORM_DEFAULTS,
} from './TagsPage.interface';

const TagsPage = () => {
  const { permissions } = usePermissionProvider();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { fqn: tagCategoryName } = useFqn();
  const tagForm = useForm<TagFormValues>({ defaultValues: TAG_FORM_DEFAULTS });
  const classificationForm = useForm<TagFormValues>({
    defaultValues: TAG_FORM_DEFAULTS,
  });
  const [classifications, setClassifications] = useState<Array<Classification>>(
    []
  );
  const [currentClassification, setCurrentClassification] =
    useState<Classification>();
  const [editTag, setEditTag] = useState<Tag>();
  const [error, setError] = useState<string>('');
  const [classificationError, setClassificationError] = useState<string>('');
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [isClassificationLoading, setIsClassificationLoading] =
    useState<boolean>(false);
  const [isTagFormLoading, setIsTagFormLoading] = useState<boolean>(false);
  const [isClassificationFormLoading, setIsClassificationFormLoading] =
    useState<boolean>(false);
  const [isTagDrawerOpen, setIsTagDrawerOpen] = useState<boolean>(false);
  const [isClassificationDrawerOpen, setIsClassificationDrawerOpen] =
    useState<boolean>(false);
  const [editClassification, setEditClassification] =
    useState<Classification>();
  const classificationDetailsRef = useRef<ClassificationDetailsRef>(null);
  const classificationRequestIdRef = useRef(0);

  const [deleteTags, setDeleteTags] = useState<DeleteTagsType>({
    data: undefined,
    state: false,
  });

  // By-id fetch (Task 8 mixed-gating note): currentClassification only ever resolves after
  // the classification list/by-name fetch above, so this is the by-id identifier form. The
  // resource-level checkPermission(Operation.X, ResourceEntity.TAG, permissions) calls below
  // stay untouched — they read a different (resource-level) permission object entirely.
  const {
    permissions: classificationPermissions,
    canEditAll: classificationCanEditAll,
    canEditDescription: classificationCanEditDescription,
    canEditDisplayName: classificationCanEditDisplayName,
    error: classificationPermissionsError,
  } = useEntityPermissions(
    ResourceEntity.CLASSIFICATION,
    { id: currentClassification?.id ?? '' },
    { enabled: Boolean(currentClassification?.id) }
  );

  useEffect(() => {
    if (classificationPermissionsError) {
      showErrorToast(classificationPermissionsError as AxiosError);
    }
  }, [classificationPermissionsError]);

  const createClassificationPermission = useMemo(
    () =>
      checkPermission(
        Operation.Create,
        ResourceEntity.CLASSIFICATION,
        permissions
      ),
    [permissions]
  );

  const isClassificationDisabled = useMemo(
    () => currentClassification?.disabled ?? false,
    [currentClassification?.disabled]
  );

  const isTier = useMemo(
    () => currentClassification?.name === 'Tier',
    [currentClassification]
  );

  const fetchClassifications = async (setCurrent?: boolean) => {
    setIsLoading(true);

    try {
      const response = await getAllClassifications({
        fields: [
          TabSpecificField.TERM_COUNT,
          TabSpecificField.OWNERS,
          TabSpecificField.DOMAINS,
        ],
        limit: 1000,
      });
      setClassifications(response.data);
      if (setCurrent && response.data.length) {
        setCurrentClassification(response.data[0]);

        navigate(getTagPath(response.data[0].fullyQualifiedName));
      }
    } catch (error) {
      const errMsg = getErrorText(
        error as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.tag-category-lowercase'),
        })
      );
      showErrorToast(errMsg);
      setError(errMsg);
    } finally {
      setIsLoading(false);
    }
  };

  const fetchCurrentClassification = async (fqn: string) => {
    // The route can change while this request is in flight (the effect below
    // bumps the id): only the current route's request may write the
    // classification, its error and the loading state.
    const requestId = classificationRequestIdRef.current;
    const isLatestRequest = () =>
      requestId === classificationRequestIdRef.current;
    setIsClassificationLoading(true);
    try {
      const currentClassification = await getClassificationByName(fqn, {
        fields: tagClassBase.getClassificationFields(),
      });
      if (!isLatestRequest()) {
        return;
      }
      if (currentClassification) {
        setClassifications((prevClassifications) =>
          prevClassifications.map((data) => {
            if (data.fullyQualifiedName === fqn) {
              return {
                ...data,
                termCount: currentClassification.termCount,
              };
            }

            return data;
          })
        );
        setCurrentClassification(currentClassification);
      } else {
        showErrorToast(t('server.unexpected-response'));
      }
    } catch (err) {
      if (isLatestRequest()) {
        const errMsg = getErrorText(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.tag-category-lowercase'),
          })
        );
        showErrorToast(errMsg);
        setClassificationError(errMsg);
        setCurrentClassification(undefined);
      }
    } finally {
      if (isLatestRequest()) {
        setIsClassificationLoading(false);
      }
    }
  };

  const handleCreateClassification = async (data: CreateClassification) => {
    try {
      const res = await createClassification(data);
      await fetchClassifications();
      setCurrentClassification({ ...res, termCount: 0 });
      navigate(getTagPath(res.fullyQualifiedName));
    } catch (error) {
      if (
        (error as AxiosError).response?.status === HTTP_STATUS_CODE.CONFLICT
      ) {
        showErrorToast(
          t('server.entity-already-exist', {
            entity: t('label.classification'),
            entityPlural: t('label.classification-lowercase-plural'),
            name: data.name,
          })
        );
      } else {
        showErrorToast(
          error as AxiosError,
          t('server.create-entity-error', {
            entity: t('label.classification-lowercase'),
          })
        );
      }

      // Rethrow so the form drawer stays open with the user's input.
      throw error;
    }
  };

  const handleAfterDeleteAction = useCallback(() => {
    if (!isUndefined(currentClassification)) {
      const renamingClassification = [...classifications].filter(
        (data) => data.id !== currentClassification.id
      );
      const updatedCurrentClassification = renamingClassification[0];
      setClassifications(renamingClassification);
      navigate(
        getTagPath(
          updatedCurrentClassification?.fullyQualifiedName ??
            updatedCurrentClassification?.name
        )
      );
    }
  }, [currentClassification, classifications, setClassifications]);

  /**
   * Takes category name and tag id and delete the tag
   * @param categoryName - tag category name
   * @param tagId -  tag id
   */
  const handleDeleteTag = async (tagId: string) => {
    try {
      const res = await deleteTag(tagId);

      if (res) {
        if (currentClassification) {
          setClassifications((prev) =>
            prev.map((item) => {
              if (
                item.fullyQualifiedName ===
                currentClassification.fullyQualifiedName
              ) {
                return {
                  ...item,
                  termCount: (item.termCount ?? 0) - 1,
                };
              }

              return item;
            })
          );
        }
        classificationDetailsRef.current?.refreshClassificationTags();
      } else {
        showErrorToast(
          t('server.delete-entity-error', {
            entity: t('label.tag-lowercase'),
          })
        );
      }
    } catch (err) {
      showErrorToast(
        err as AxiosError,
        t('server.delete-entity-error', {
          entity: t('label.tag-lowercase'),
        })
      );
    } finally {
      setDeleteTags({ data: undefined, state: false });
    }
  };

  /**
   * It redirects to respective function call based on tag/Classification
   */
  const handleConfirmClick = useCallback(async () => {
    if (deleteTags.data?.id) {
      await handleDeleteTag(deleteTags.data.id);
    }
  }, [deleteTags.data?.id, handleDeleteTag]);

  // Rejects on failure so the edit drawer can stay open; inline edits use the
  // non-throwing handleUpdateClassification below.
  const updateClassification = useCallback(
    async (updatedClassification: Classification) => {
      if (!isUndefined(currentClassification)) {
        const patchData = compare(currentClassification, updatedClassification);
        try {
          const response = await patchClassification(
            currentClassification?.id ?? '',
            patchData
          );

          setClassifications((prev) =>
            prev.map((item) => {
              if (
                item.fullyQualifiedName ===
                currentClassification.fullyQualifiedName
              ) {
                return {
                  ...item,
                  ...response,
                };
              }

              return item;
            })
          );
          setCurrentClassification((prev) => ({ ...prev, ...response }));

          if (
            currentClassification?.fullyQualifiedName !==
              updatedClassification.fullyQualifiedName ||
            currentClassification?.name !== updatedClassification.name
          ) {
            navigate(getTagPath(response.fullyQualifiedName));
          }
        } catch (error) {
          if (
            (error as AxiosError).response?.status === HTTP_STATUS_CODE.CONFLICT
          ) {
            showErrorToast(
              t('server.entity-already-exist', {
                entity: t('label.classification'),
                entityPlural: t('label.classification-lowercase-plural'),
                name: updatedClassification.name,
              })
            );
          } else {
            showErrorToast(
              error as AxiosError,
              t('server.entity-updating-error', {
                entity: t('label.classification-lowercase'),
              })
            );
          }

          throw error;
        }
      }
    },
    [currentClassification, navigate]
  );

  const handleUpdateClassification = useCallback(
    async (updatedClassification: Classification) => {
      try {
        await updateClassification(updatedClassification);
      } catch {
        // Error toast already shown by updateClassification.
      }
    },
    [updateClassification]
  );

  const handleClassificationDomainsUpdate = useCallback(
    (id: string, domains?: EntityReference[]) =>
      setCurrentClassification((prev) =>
        prev?.id === id ? { ...prev, domains } : prev
      ),
    []
  );

  const handleCreatePrimaryTag = async (data: CreateTag) => {
    try {
      await createTag({
        ...data,
        classification: currentClassification?.fullyQualifiedName,
      });

      setClassifications((prevClassifications) => {
        return prevClassifications.map((data) => {
          if (
            data.fullyQualifiedName ===
            currentClassification?.fullyQualifiedName
          ) {
            return {
              ...data,
              termCount: (data.termCount ?? 0) + 1,
            };
          }

          return data;
        });
      });
      classificationDetailsRef.current?.refreshClassificationTags();
    } catch (error) {
      if (
        (error as AxiosError).response?.status === HTTP_STATUS_CODE.CONFLICT
      ) {
        showErrorToast(
          t('server.entity-already-exist', {
            entity: t('label.tag'),
            entityPlural: t('label.tag-lowercase-plural'),
            name: data.name,
          })
        );
      } else {
        showErrorToast(
          error as AxiosError,
          t('server.create-entity-error', {
            entity: t('label.tag-lowercase'),
          })
        );
      }

      throw error;
    }
  };

  const handleUpdatePrimaryTag = async (updatedData: Tag) => {
    if (!isUndefined(editTag)) {
      const patchData = compare(editTag, updatedData);
      try {
        await patchTag(editTag.id ?? '', patchData);
        classificationDetailsRef.current?.refreshClassificationTags();
      } catch (error) {
        if (
          (error as AxiosError).response?.status === HTTP_STATUS_CODE.CONFLICT
        ) {
          showErrorToast(
            t('server.entity-already-exist', {
              entity: t('label.tag'),
              entityPlural: t('label.tag-lowercase-plural'),
              name: updatedData.name,
            })
          );
        } else {
          showErrorToast(
            error as AxiosError,
            t('server.entity-updating-error', {
              entity: t('label.tag-lowercase'),
            })
          );
        }

        throw error;
      }
    }
  };

  const handleActionDeleteTag = useCallback(
    (record: Tag) => {
      if (currentClassification) {
        setDeleteTags({
          data: {
            id: record.id,
            name: record.name,
            categoryName: currentClassification?.fullyQualifiedName,
            isCategory: false,
            status: 'waiting',
          },
          state: true,
        });
      }
    },
    [currentClassification]
  );

  const handleToggleDisable = useCallback(async (tag: Tag) => {
    try {
      const updatedTag = {
        ...tag,
        disabled: !tag.disabled,
      };
      const patchData = compare(tag, updatedTag);
      await patchTag(tag.id ?? '', patchData);
      classificationDetailsRef.current?.refreshClassificationTags();
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', {
          entity: t('label.tag-lowercase'),
        })
      );
    }
  }, []);

  useEffect(() => {
    // A route change supersedes any classification load still in flight, also
    // when the new route (/tags) starts none.
    classificationRequestIdRef.current += 1;
    setClassificationError('');
    setIsClassificationLoading(false);
    /**
     * If ClassificationName is present then fetch that category
     */
    if (tagCategoryName) {
      const isTier = tagCategoryName.startsWith(TIER_CATEGORY);
      fetchCurrentClassification(isTier ? TIER_CATEGORY : tagCategoryName);
    }
  }, [tagCategoryName]);

  useEffect(() => {
    /**
     * Fetch all classifications initially
     * Do not set current if we already have currentClassification set
     */
    fetchClassifications(!tagCategoryName);
  }, []);

  const handleAddTagSubmit = useCallback(
    async (data: CreateTag | Tag) => {
      if (editTag) {
        await handleUpdatePrimaryTag({ ...editTag, ...data } as Tag);
      } else {
        await handleCreatePrimaryTag(data as CreateTag);
      }
    },
    [editTag, handleUpdatePrimaryTag, handleCreatePrimaryTag]
  );

  const handleCancelClassificationDelete = useCallback(() => {
    setDeleteTags({ data: undefined, state: false });
  }, []);

  // Each of these ORs the resource-level TAG permission (untouched — a separate,
  // checkPermission-driven object per the batch's decision-tree rule 3) with the
  // classification's own canEditAll: a classification-level EditAll grants full tag
  // management within it regardless of the more granular TAG resource permission. Every
  // site below is a bare classificationPermissions.EditAll read (not OR'd against another
  // field of the same object), so classificationCanEditAll is a pure rename, not an
  // explicit-deny-wins fix.
  const createTagsPermission = useMemo(
    () =>
      checkPermission(Operation.Create, ResourceEntity.TAG, permissions) ||
      classificationCanEditAll,
    [permissions, classificationCanEditAll]
  );

  const editTagsDescriptionPermission = useMemo(
    () =>
      checkPermission(
        Operation.EditDescription,
        ResourceEntity.TAG,
        permissions
      ) || classificationCanEditAll,
    [permissions, classificationCanEditAll]
  );

  const editTagsDisplayNamePermission = useMemo(
    () =>
      checkPermission(
        Operation.EditDisplayName,
        ResourceEntity.TAG,
        permissions
      ) || classificationCanEditAll,
    [permissions, classificationCanEditAll]
  );

  const editTagsPermission = useMemo(
    () =>
      checkPermission(Operation.EditAll, ResourceEntity.TAG, permissions) ||
      classificationCanEditAll,
    [permissions, classificationCanEditAll]
  );

  const tagsFormPermissions = useMemo(
    () => ({
      createTags: createTagsPermission,
      editAll: editTagsPermission,
      editDescription: editTagsDescriptionPermission,
      editDisplayName: editTagsDisplayNamePermission,
    }),
    [
      createTagsPermission,
      editTagsPermission,
      editTagsDescriptionPermission,
      editTagsDisplayNamePermission,
    ]
  );

  // editDescription/editDisplayName are explicit-deny-wins fixes (Task 6 Finding 1): the old
  // raw `EditAll || EditField` OR let a classification-level EditAll override an explicit
  // per-field deny; canEditDescription/canEditDisplayName prioritize the field-specific key
  // and only fall back to EditAll when the field key is absent.
  const classificationFormPermissions = useMemo(
    () => ({
      createTags: createClassificationPermission,
      editAll: classificationCanEditAll,
      editDescription: classificationCanEditDescription,
      editDisplayName: classificationCanEditDisplayName,
    }),
    [
      createClassificationPermission,
      classificationCanEditAll,
      classificationCanEditDescription,
      classificationCanEditDisplayName,
    ]
  );

  const disableEditButton = useMemo(
    () =>
      !(
        editTagsDescriptionPermission ||
        editTagsDisplayNamePermission ||
        editTagsPermission
      ) || isClassificationDisabled,
    [
      editTagsDescriptionPermission,
      editTagsDisplayNamePermission,
      editTagsPermission,
      isClassificationDisabled,
    ]
  );

  const tagsFormHeader = useMemo(
    () =>
      editTag
        ? t('label.edit-entity', {
            entity: t('label.tag'),
          })
        : t('message.adding-new-tag', {
            categoryName: getEntityName(currentClassification),
          }),
    [editTag, currentClassification]
  );

  const handleTagDrawerClose = useCallback(() => {
    setIsTagDrawerOpen(false);
    tagForm.reset();
    setEditTag(undefined);
  }, [tagForm]);

  const handleTagDrawerOpen = useCallback(() => {
    setIsTagDrawerOpen(true);
  }, []);

  const handleClassificationDrawerClose = useCallback(() => {
    setIsClassificationDrawerOpen(false);
    setEditClassification(undefined);
    classificationForm.reset();
  }, [classificationForm]);

  const handleClassificationDrawerOpen = useCallback(() => {
    setEditClassification(undefined);
    setIsClassificationDrawerOpen(true);
    classificationForm.reset();
  }, [classificationForm]);

  const handleEditClassificationClick = useCallback(() => {
    setEditClassification(currentClassification);
    setIsClassificationDrawerOpen(true);
  }, [currentClassification]);

  const handleTagFormSubmit = useCallback(
    async (formData: CreateTag) => {
      setIsTagFormLoading(true);
      try {
        await handleAddTagSubmit(formData);
        handleTagDrawerClose();
      } finally {
        setIsTagFormLoading(false);
      }
    },
    [handleAddTagSubmit, handleTagDrawerClose]
  );

  const handleClassificationFormSubmit = useCallback(
    async (formData: CreateClassification) => {
      setIsClassificationFormLoading(true);
      try {
        if (editClassification) {
          await updateClassification({
            ...editClassification,
            ...formData,
          } as Classification);
        } else {
          await handleCreateClassification(formData);
        }
        handleClassificationDrawerClose();
      } finally {
        setIsClassificationFormLoading(false);
      }
    },
    [
      editClassification,
      updateClassification,
      handleCreateClassification,
      handleClassificationDrawerClose,
    ]
  );

  const handleEditTagClick = useCallback(
    (selectedTag: Tag) => {
      setEditTag(selectedTag);
      handleTagDrawerOpen();
    },
    [handleTagDrawerOpen]
  );

  const handleAddNewTagClick = useCallback(() => {
    setEditTag(undefined);
    tagForm.reset();
    handleTagDrawerOpen();
  }, [handleTagDrawerOpen, tagForm]);

  const classificationNavItems = useMemo(
    () =>
      classifications.map((category: Classification) => ({
        label: getEntityName(category),
        href: getTagPath(category.fullyQualifiedName),
        dataTestId: 'side-panel-classification',
        badge: (
          <Box align="center" className="tw:ml-2 tw:shrink-0" gap={1}>
            {category.disabled && (
              <Badge
                color="gray"
                data-testid="disabled"
                size="sm"
                type="pill-color">
                {t('label.disabled')}
              </Badge>
            )}
            <Badge color="gray" size="sm" type="pill-color">
              <span data-testid="filter-count">{category.termCount ?? 0}</span>
            </Badge>
          </Box>
        ),
      })),
    [classifications, t]
  );

  const leftPanelLayout = useMemo(
    () => (
      <div className="h-full" data-testid="tags-left-panel">
        <TagsLeftPanelSkeleton loading={isLoading}>
          <div
            className="p-y-xs d-flex flex-col"
            data-testid="data-summary-container">
            <div className="p-x-sm m-b-sm">
              {createClassificationPermission && (
                <Button
                  className="tw:w-full tw:*:data-icon:text-utility-brand-600"
                  color="secondary"
                  data-testid="add-classification"
                  iconLeading={Plus}
                  size="sm"
                  onClick={() => {
                    classificationForm.reset();
                    handleClassificationDrawerOpen();
                  }}>
                  <Typography
                    className="tw:text-brand-tertiary"
                    weight="regular">
                    {t('label.add-entity', {
                      entity: t('label.classification'),
                    })}
                  </Typography>
                </Button>
              )}
            </div>

            <nav
              aria-label={t('label.classification-plural')}
              data-testid="classification-nav">
              <NavList
                activeUrl={getTagPath(
                  currentClassification?.fullyQualifiedName ?? tagCategoryName
                )}
                className="tw:mt-0 tw:px-2 tw:lg:px-2"
                items={classificationNavItems}
                size="sm"
              />
            </nav>
          </div>
        </TagsLeftPanelSkeleton>
      </div>
    ),
    [
      isLoading,
      classificationNavItems,
      currentClassification,
      tagCategoryName,
      createClassificationPermission,
      handleClassificationDrawerOpen,
      classificationForm,
      t,
    ]
  );

  const classificationEmptyState = (
    <Box className="content-height-with-resizable-panel tw:relative tw:rounded-[10px]">
      <FeaturesPlaceholder
        actions={
          createClassificationPermission
            ? [
                {
                  key: 'new-classification',
                  label: t('label.new-classification'),
                  color: 'primary',
                  iconLeading: Plus,
                  onPress: handleClassificationDrawerOpen,
                },
              ]
            : undefined
        }
        description={t('message.classification-empty-state-description')}
        features={[
          {
            key: 'create',
            icon: <Grid01 className="tw:text-fg-brand-primary" />,
            title: t('label.create-a-classification'),
            description: t('message.classification-create-description'),
          },
          {
            key: 'tags',
            icon: <Tag01 className="tw:text-fg-warning-primary" />,
            title: t('label.add-tags-inside-it'),
            description: t('message.classification-add-tags-description'),
          },
          {
            key: 'assets',
            icon: <Star01 className="tw:text-fg-success-primary" />,
            title: t('label.tag-your-assets'),
            description: t('message.classification-tag-assets-description'),
          },
        ]}
        title={t('message.classification-empty-state-title')}
      />
    </Box>
  );

  const renderLoadError = (message: string) => (
    <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
      <NoDataPlaceholder data-testid="no-data-placeholder" title={message} />
    </div>
  );

  const deleteTagName = deleteTags.data?.name ?? '';

  if (isLoading) {
    return <Loader />;
  }
  if (error) {
    return renderLoadError(error);
  }

  return (
    <div>
      {classifications.length === 0 && !classificationError ? (
        classificationEmptyState
      ) : (
        <ResizableLeftPanels
          showLearningIcon
          className="content-height-with-resizable-panel"
          firstPanel={{
            className: 'content-resizable-panel-container',
            cardClassName: 'tw:dark:bg-surface',
            minWidth: 280,
            flex: 0.13,
            children: leftPanelLayout,
            title: t('label.classification-plural'),
          }}
          learningPageId={LEARNING_PAGE_IDS.CLASSIFICATION}
          learningTitle={t('label.classification-plural')}
          pageTitle={getEntityName(currentClassification)}
          secondPanel={{
            children: (
              <>
                {classificationError ? (
                  renderLoadError(classificationError)
                ) : (
                  <ClassificationDetails
                    classificationPermissions={classificationPermissions}
                    currentClassification={currentClassification}
                    deleteTags={deleteTags}
                    disableEditButton={disableEditButton}
                    handleActionDeleteTag={handleActionDeleteTag}
                    handleAddNewTagClick={handleAddNewTagClick}
                    handleAfterDeleteAction={handleAfterDeleteAction}
                    handleClassificationDomainsUpdate={
                      handleClassificationDomainsUpdate
                    }
                    handleEditClassificationClick={
                      handleEditClassificationClick
                    }
                    handleEditTagClick={handleEditTagClick}
                    handleToggleDisable={handleToggleDisable}
                    handleUpdateClassification={handleUpdateClassification}
                    isAddingTag={false}
                    isClassificationLoading={isClassificationLoading}
                    ref={classificationDetailsRef}
                  />
                )}

                <DeleteModal
                  entityTitle={deleteTagName}
                  message={t('message.delete-entity-message', {
                    entity: deleteTagName,
                  })}
                  open={deleteTags.state}
                  onCancel={handleCancelClassificationDelete}
                  onDelete={handleConfirmClick}
                />
              </>
            ),
            className: 'content-resizable-panel-container',
            minWidth: 800,
            flex: 0.87,
          }}
        />
      )}

      <TagFormDrawer
        editTag={editTag}
        form={tagForm}
        isLoading={isTagFormLoading}
        isParentAutoClassificationEnabled={
          currentClassification?.autoClassificationConfig?.enabled ?? false
        }
        isTier={isTier}
        open={isTagDrawerOpen}
        permissions={tagsFormPermissions}
        tagsFormHeader={tagsFormHeader}
        onClose={handleTagDrawerClose}
        onSubmit={handleTagFormSubmit}
      />

      <ClassificationFormDrawer
        classifications={classifications}
        editClassification={editClassification}
        form={classificationForm}
        isLoading={isClassificationFormLoading}
        isSystemClassification={
          editClassification?.provider === ProviderType.System
        }
        isTier={isTier}
        open={isClassificationDrawerOpen}
        permissions={classificationFormPermissions}
        onClose={handleClassificationDrawerClose}
        onSubmit={handleClassificationFormSubmit}
      />
    </div>
  );
};

export default withPageLayout(TagsPage);
