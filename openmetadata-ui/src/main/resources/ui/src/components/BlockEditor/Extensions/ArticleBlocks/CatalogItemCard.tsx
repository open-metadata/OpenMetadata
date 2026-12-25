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

import { Tooltip } from '@openmetadata/ui-core-components';
import {
  ArticleEdit,
  ArticleLock,
  ArticleOpenPage,
} from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ClientErrors } from '../../../../enums/Axios.enum';
import {
  ARTICLE_BUTTON,
  CATALOG_CARD,
} from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import {
  CATALOG_KIND_LABELS,
  CATALOG_KIND_WORDS,
} from './catalogItem.constants';
import { CatalogItemKey } from './catalogItem.types';
import { getCatalogItemQuery } from './catalogItem.utils';
import CatalogItemDetails from './CatalogItemDetails';
import { KIND_ICONS } from './CatalogItemIcon';

interface CatalogItemCardProps {
  item: Pick<CatalogItemKey, 'assetType' | 'kind'> & { id: string | null };
  canPick: boolean;
  onChoose: () => void;
}

const getStatus = (error: unknown) =>
  error instanceof AxiosError ? error.response?.status : undefined;

const isLocked = (error: unknown) =>
  getStatus(error) === ClientErrors.FORBIDDEN;

const isGone = (error: unknown) => getStatus(error) === ClientErrors.NOT_FOUND;

/** What a block says when it has nothing to show, or has not read it yet. */
const getNoteKey = (
  { kind, id }: CatalogItemCardProps['item'],
  canPick: boolean,
  error: Error | null
): string => {
  let key = CATALOG_KIND_LABELS[kind];
  if (isLocked(error)) {
    key = 'message.catalog-item-locked';
  } else if (isGone(error)) {
    key = canPick
      ? 'message.catalog-item-gone-choose-another'
      : 'message.catalog-item-gone';
  } else if (error) {
    key = 'message.catalog-item-unavailable';
  } else if (!id) {
    key = CATALOG_KIND_WORDS[kind][canPick ? 'choose' : 'none'];
  }

  return key;
};

/** A block without anything to show, which an editor presses to choose something. */
const CatalogItemNote: FC<CatalogItemCardProps & { error: Error | null }> = ({
  item,
  canPick,
  error,
  onChoose,
}) => {
  const { t } = useTranslation();
  const Icon = isLocked(error) ? ArticleLock : KIND_ICONS[item.kind];
  const content = (
    <>
      <Icon aria-hidden="true" className="tw:flex-none" size={17} />
      <span>{t(getNoteKey(item, canPick, error))}</span>
    </>
  );

  return canPick && (isGone(error) || !item.id) ? (
    <button
      className={CATALOG_CARD.noteButton}
      type="button"
      onClick={onChoose}>
      {content}
    </button>
  ) : (
    <div className={CATALOG_CARD.note}>{content}</div>
  );
};

/**
 * Something from the catalog inside an article, as it is now and as far as the reader may see it.
 * The server decides that when the item is read, so a refusal shows no name.
 */
const CatalogItemCard: FC<CatalogItemCardProps> = (props) => {
  const { t } = useTranslation();
  const {
    item: { kind, id, assetType },
    canPick,
    onChoose,
  } = props;
  const { data, error } = useQuery({
    ...getCatalogItemQuery({ kind, id: id ?? '', assetType }),
    enabled: Boolean(id),
  });

  return data ? (
    <CatalogItemDetails
      facts={data}
      kind={kind}
      tools={
        <>
          {canPick && (
            <Tooltip title={t('label.choose-another')}>
              <button
                aria-label={t('label.choose-another')}
                className={ARTICLE_BUTTON.iconSmall}
                type="button"
                onClick={onChoose}>
                <ArticleEdit size={15} />
              </button>
            </Tooltip>
          )}
          {!data.isDeleted && (
            <Tooltip title={t('label.open-in-new-tab')}>
              <Link
                aria-label={t('label.open-entity', { entity: data.name })}
                className={ARTICLE_BUTTON.iconSmall}
                rel="noopener noreferrer"
                target="_blank"
                to={data.link}>
                <ArticleOpenPage size={15} />
              </Link>
            </Tooltip>
          )}
        </>
      }
    />
  ) : (
    <CatalogItemNote {...props} error={error} />
  );
};

export default CatalogItemCard;
