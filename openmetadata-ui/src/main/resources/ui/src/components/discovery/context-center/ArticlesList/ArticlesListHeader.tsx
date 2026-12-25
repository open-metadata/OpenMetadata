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
import { Box, Button, Dropdown } from '@openmetadata/ui-core-components';
import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import LimitWrapper from '../../../../hoc/LimitWrapper';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { deleteKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import ContextCenterHeader from '../../../ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import DeleteFolderButton from '../DeleteFolderButton/DeleteFolderButton';

interface ArticlesListHeaderProps {
  canCreate: boolean;
  canDelete: boolean;
  /** Set while the list is filtered to a folder; it can be deleted from here. */
  folder?: KnowledgePage;
  /** The folder or domain the list is filtered to; the breadcrumb leads back out of it. */
  scopeLabel?: string;
  searchText: string;
  onCreateArticle: () => void;
  onCreateQuickLink: () => void;
  onSearch: (text: string) => void;
}

const ArticlesListHeader: FC<ArticlesListHeaderProps> = ({
  canCreate,
  canDelete,
  folder,
  scopeLabel,
  searchText,
  onCreateArticle,
  onCreateQuickLink,
  onSearch,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const listPath = contextCenterClassBase.getArticlesListPath();
  const articles = t('label.article-plural');

  const handleFolderDeleted = () => {
    navigate(listPath, { replace: true });
    void queryClient.invalidateQueries({
      queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
    });
  };

  return (
    <ContextCenterHeader
      actionsSlot={
        <Box align="center" gap={2}>
          {folder && canDelete ? (
            <DeleteFolderButton
              message={t('message.delete-article-folder')}
              name={scopeLabel ?? ''}
              // Not recursive: the server refuses while the folder still holds articles, which a
              // page delete would remove for good.
              onDelete={() => deleteKnowledgePage(folder.id, false, true)}
              onDeleted={handleFolderDeleted}
            />
          ) : null}
          {canCreate ? (
            <LimitWrapper resource="knowledgeCenter">
              <Dropdown.Root>
                <Button
                  color="primary"
                  data-testid="create-knowledge-page-btn"
                  iconTrailing={ChevronDown}
                  size="sm">
                  {t('label.create')}
                </Button>
                <Dropdown.Popover className="tw:w-30">
                  <Dropdown.Menu
                    aria-label={t('label.create')}
                    selectionMode="none">
                    <Dropdown.Item
                      data-testid="create-article-btn"
                      onAction={onCreateArticle}>
                      {t('label.article')}
                    </Dropdown.Item>
                    <Dropdown.Item
                      data-testid="create-quick-link-btn"
                      onAction={onCreateQuickLink}>
                      {t('label.quick-link')}
                    </Dropdown.Item>
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
            </LimitWrapper>
          ) : null}
        </Box>
      }
      breadcrumbs={
        scopeLabel
          ? [{ label: articles, href: listPath }, { label: scopeLabel }]
          : [{ label: articles }]
      }
      searchPlaceholder={t('label.search-entity', { entity: articles })}
      searchQuery={searchText}
      subtitle={t('message.internal-knowledge-base-agent-training')}
      title={scopeLabel ?? articles}
      onSearch={onSearch}
    />
  );
};

export default ArticlesListHeader;
