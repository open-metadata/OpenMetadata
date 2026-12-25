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
  ArticleCheck,
  ArticleDataAsset,
  ArticleLineageArrow,
  ArticleLock,
  ArticleMetric,
  ArticleQuality,
  ArticleTerm,
  IconProps,
} from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { FC, Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ClientErrors } from '../../../../enums/Axios.enum';
import {
  ARTICLE_TAG,
  CATALOG_CARD,
} from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { CATALOG_KIND_LABELS } from './catalogItem.constants';
import { CatalogItemFacts, CatalogKind } from './catalogItem.types';
import { getCatalogItemQuery } from './catalogItem.utils';
import CatalogItemPicker from './CatalogItemPicker';

interface CatalogItemCardProps {
  kind: CatalogKind;
  id: string | null;
  canPick: boolean;
  onPick: (id: string) => void;
}

const ICONS: Record<CatalogKind, FC<IconProps>> = {
  table: ArticleDataAsset,
  metric: ArticleMetric,
  term: ArticleTerm,
  lineage: ArticleDataAsset,
  quality: ArticleQuality,
};

const getStatus = (error: unknown) =>
  error instanceof AxiosError ? error.response?.status : undefined;

/** Why a block has nothing to show, or nothing while it is still being read or picked. */
const getMessageKey = (error: unknown) => {
  const status = getStatus(error);
  let key = '';
  if (status === ClientErrors.FORBIDDEN) {
    key = 'message.catalog-item-locked';
  } else if (status === ClientErrors.NOT_FOUND) {
    key = 'message.catalog-item-gone';
  } else if (error) {
    key = 'message.catalog-item-unavailable';
  }

  return key;
};

const TestResults: FC<Pick<CatalogItemFacts, 'tests'>> = ({ tests }) => {
  const { t } = useTranslation();
  if (!tests) {
    return null;
  }
  const isPassing = tests.total > 0 && tests.passed === tests.total;

  return (
    <span className={isPassing ? ARTICLE_TAG.approved : ARTICLE_TAG.waiting}>
      {isPassing && <ArticleCheck size={13} />}
      {tests.total > 0
        ? t('message.tests-passing', tests)
        : t('message.no-tests-yet')}
    </span>
  );
};

const LineageRow: FC<Pick<CatalogItemFacts, 'lineage' | 'name'>> = ({
  lineage,
  name,
}) => {
  const { t } = useTranslation();
  const steps = [
    { key: 'upstream', ...lineage?.upstream },
    { key: 'item', name, isMetric: false, others: 0 },
    { key: 'downstream', ...lineage?.downstream },
  ].filter((step) => step.name);

  return (
    <div className={CATALOG_CARD.lineage}>
      {steps.map((step, index) => (
        <Fragment key={step.key}>
          {index > 0 && (
            <ArticleLineageArrow
              className={CATALOG_CARD.arrow}
              height={12}
              width={22}
            />
          )}
          <span className={CATALOG_CARD.step}>
            {step.isMetric ? (
              <ArticleMetric className="tw:flex-none" size={16} />
            ) : (
              <ArticleDataAsset className="tw:flex-none" size={16} />
            )}
            <span className={CATALOG_CARD.stepName}>
              {step.name}
              {step.others
                ? ` ${t('message.count-more', { count: step.others })}`
                : ''}
            </span>
          </span>
        </Fragment>
      ))}
    </div>
  );
};

const ItemWords: FC<{ facts: CatalogItemFacts }> = ({ facts }) => (
  <div className={CATALOG_CARD.words}>
    {facts.isDeleted ? (
      <span className={CATALOG_CARD.nameMuted}>{facts.name}</span>
    ) : (
      <Link className={CATALOG_CARD.name} to={facts.link}>
        {facts.name}
      </Link>
    )}
    <div className={CATALOG_CARD.summary}>{facts.summary}</div>
  </div>
);

const ItemTags: FC<{ facts: CatalogItemFacts }> = ({ facts }) => {
  const { t } = useTranslation();

  return facts.isDeleted ? (
    <span className={ARTICLE_TAG.failed}>{t('label.deleted')}</span>
  ) : (
    <>
      {facts.tag && <span className={ARTICLE_TAG.info}>{facts.tag}</span>}
      <TestResults tests={facts.tests} />
    </>
  );
};

const ItemFacts: FC<{ facts: CatalogItemFacts }> = ({ facts }) => (
  <>
    <ItemWords facts={facts} />
    <ItemTags facts={facts} />
  </>
);

const NoFacts: FC<{ label: string; error: Error | null }> = ({
  label,
  error,
}) => {
  const { t } = useTranslation();

  return (
    <div className={CATALOG_CARD.words}>
      <span className={CATALOG_CARD.name}>{label}</span>
      <div className={CATALOG_CARD.summary}>
        {error ? t(getMessageKey(error)) : ''}
      </div>
    </div>
  );
};

/**
 * Something from the catalog inside an article, as it is now and as far as the reader may see it.
 * The server decides that when the item is read, so a refusal shows no name.
 */
const CatalogItemCard: FC<CatalogItemCardProps> = ({
  kind,
  id,
  canPick,
  onPick,
}) => {
  const { t } = useTranslation();
  const { data, error } = useQuery({
    ...getCatalogItemQuery(kind, id ?? '', t),
    enabled: Boolean(id),
  });
  const Icon = ICONS[kind];
  const label = t(CATALOG_KIND_LABELS[kind]);
  const isLocked = getStatus(error) === ClientErrors.FORBIDDEN;

  if (kind === 'lineage' && data && !data.isDeleted) {
    return (
      <div className={CATALOG_CARD.lineageFrame} contentEditable={false}>
        <div className={CATALOG_CARD.lineageLabel}>{label}</div>
        <LineageRow lineage={data.lineage} name={data.name} />
      </div>
    );
  }

  return (
    <div className={CATALOG_CARD.frame} contentEditable={false}>
      <span className={error ? CATALOG_CARD.iconMuted : CATALOG_CARD.icon}>
        {isLocked ? <ArticleLock size={18} /> : <Icon size={18} />}
      </span>
      {data ? (
        <ItemFacts facts={data} />
      ) : (
        <NoFacts error={error} label={label} />
      )}
      {!id && canPick && <CatalogItemPicker kind={kind} onPick={onPick} />}
    </div>
  );
};

export default CatalogItemCard;
