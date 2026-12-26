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
  ArticleCertified,
  ArticleCheck,
  ArticleIncident,
  ArticleLineageArrow,
  ArticleTag,
} from '@openmetadata/ui-core-components/icons';
import { FC, Fragment, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { EntityReference } from '../../../../generated/entity/type';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { getRandomColor } from '../../../../utils/ColorUtils';
import { getInitials } from '../../../discovery/context-center/ArticlePage/ArticlePage.utils';
import { ARTICLE_STATUS_LABELS } from '../../../discovery/context-center/ArticlesList/ArticlesList.constants';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import ProfilePicture from '../../../common/ProfilePicture/ProfilePicture';
import {
  ARTICLE_CERTIFICATION,
  ARTICLE_TAG,
  CATALOG_CARD,
} from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { CatalogItemFacts, CatalogKind } from './catalogItem.types';
import { getTestWords } from './catalogItem.utils';
import CatalogItemIcon from './CatalogItemIcon';

interface CatalogItemDetailsProps {
  kind: CatalogKind;
  facts: CatalogItemFacts;
  /** Buttons to change or open the item. */
  tools: ReactNode;
}

const ItemName: FC<{ facts: CatalogItemFacts }> = ({ facts }) =>
  facts.isDeleted ? (
    <span className={CATALOG_CARD.nameGone}>{facts.name}</span>
  ) : (
    <Link className={CATALOG_CARD.name} to={facts.link}>
      {facts.name}
    </Link>
  );

const ItemTag: FC<{ facts: CatalogItemFacts }> = ({ facts }) => {
  const { t } = useTranslation();
  let tag: ReactNode = null;
  if (facts.isDeleted) {
    tag = <span className={CATALOG_CARD.gone}>{t('label.deleted')}</span>;
  } else if (facts.status) {
    const isApproved = facts.status === EntityStatus.Approved;
    tag = (
      <span className={isApproved ? CATALOG_CARD.approved : CATALOG_CARD.info}>
        {t(ARTICLE_STATUS_LABELS[facts.status] ?? facts.status)}
      </span>
    );
  }

  return tag;
};

/** Only people have a picture. A team shows its initials, as it does in the properties. */
const OwnerAvatar: FC<{ owner: EntityReference }> = ({ owner }) => {
  const name = getEntityName(owner);

  return owner.type === EntityType.TEAM ? (
    <span
      aria-hidden="true"
      className={CATALOG_CARD.team}
      style={{ backgroundColor: getRandomColor(name).color }} // style-guard-allow: every team has a colour of its own
    >
      {getInitials(name)}
    </span>
  ) : (
    <span aria-hidden="true" className="tw:flex">
      <ProfilePicture
        borderless
        avatarType="solid"
        className="tw:size-5"
        displayName={owner.displayName}
        name={owner.name ?? ''}
        size="xxs"
      />
    </span>
  );
};

const ItemFacts: FC<{ facts: CatalogItemFacts }> = ({
  facts: { owners, tier, certification },
}) =>
  owners.length > 0 || tier || certification ? (
    <div className={CATALOG_CARD.facts}>
      {owners.map((owner) => (
        <span className={CATALOG_CARD.owner} key={owner.id}>
          <OwnerAvatar owner={owner} />
          {getEntityName(owner)}
        </span>
      ))}
      {tier && (
        <span className={CATALOG_CARD.tier}>
          <ArticleTag aria-hidden="true" size={12} />
          {tier}
        </span>
      )}
      {certification && (
        <span className={CATALOG_CARD.certified}>
          <ArticleCertified
            aria-hidden="true"
            className={
              ARTICLE_CERTIFICATION[certification.fqn] ??
              'tw:text-article-text-muted'
            }
            size={16}
          />
          {certification.name}
        </span>
      )}
    </div>
  ) : null;

const TestResults: FC<{
  tests: NonNullable<CatalogItemFacts['tests']>;
}> = ({ tests }) => {
  const { t } = useTranslation();
  const isPassing = tests.total > 0 && tests.passed === tests.total;
  const Icon = isPassing ? ArticleCheck : ArticleIncident;

  return (
    <span className={isPassing ? ARTICLE_TAG.approved : ARTICLE_TAG.warning}>
      {tests.total > 0 && <Icon aria-hidden="true" size={13} />}
      {getTestWords(t, tests)}
    </span>
  );
};

const LineageRow: FC<{ facts: CatalogItemFacts }> = ({
  facts: { lineage, name, entityType },
}) => {
  const { t } = useTranslation();
  const steps = [
    { key: 'upstream', ...lineage?.upstream },
    { key: 'item', name, type: entityType, others: 0 },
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
            <CatalogItemIcon size={16} type={step.type} />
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

/** What is known now about an item the reader may open. */
const CatalogItemDetails: FC<CatalogItemDetailsProps> = ({
  kind,
  facts,
  tools,
}) => {
  const { t } = useTranslation();

  if (kind === 'lineage') {
    return (
      <div className={CATALOG_CARD.frame}>
        <div className={CATALOG_CARD.lineageOf}>
          <span className={CATALOG_CARD.lineageLabel}>
            {t('label.lineage-of')}
          </span>
          <ItemName facts={facts} />
          <ItemTag facts={facts} />
          <span className={CATALOG_CARD.toolsInRow}>{tools}</span>
        </div>
        {!facts.isDeleted && <LineageRow facts={facts} />}
      </div>
    );
  }

  return (
    <div className={CATALOG_CARD.frame}>
      <div className={CATALOG_CARD.row}>
        <span className={CATALOG_CARD.icon}>
          <CatalogItemIcon size={18} type={facts.entityType} />
        </span>
        <div className={CATALOG_CARD.words}>
          <div className={CATALOG_CARD.title}>
            <ItemName facts={facts} />
            <ItemTag facts={facts} />
          </div>
          <div className={CATALOG_CARD.place}>{facts.place}</div>
          {!facts.tests && (
            <>
              {facts.description && (
                <div className={CATALOG_CARD.description}>
                  {facts.description}
                </div>
              )}
              <ItemFacts facts={facts} />
            </>
          )}
        </div>
        {facts.tests && !facts.isDeleted && <TestResults tests={facts.tests} />}
      </div>
      <span className={CATALOG_CARD.tools}>{tools}</span>
    </div>
  );
};

export default CatalogItemDetails;
