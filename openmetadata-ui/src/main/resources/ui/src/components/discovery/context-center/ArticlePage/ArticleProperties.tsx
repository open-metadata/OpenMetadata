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
  ArticleDomain,
  ArticleOpen,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { useEntityRules } from '../../../../hooks/useEntityRules';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import DomainSelectableList from '../../../common/DomainSelectableList/DomainSelectableList.component';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { ARTICLE_PROPERTY } from './ArticlePage.styles';
import { ArticleChange } from './ArticlePage.types';
import CertificationProperty from './CertificationProperty';
import DataAssetsProperty from './DataAssetsProperty';
import DataProductsProperty from './DataProductsProperty';
import PropertyItem from './PropertyItem';
import PropertyPeople from './PropertyPeople';
import { TagsProperty, TermsProperty, TierProperty } from './TagProperties';
import { useArticleProperties } from './useArticleProperties';

interface ArticlePropertiesProps {
  article: KnowledgePage;
  /** Whether nothing can be set now, whoever is looking. */
  isReadOnly: boolean;
  onArticleChange: ArticleChange;
}

/** How many properties wait behind the button. */
const MORE_COUNT = 5;

/** What is known about an article beside its text. Whoever may set a property opens its picker here. */
const ArticleProperties: FC<ArticlePropertiesProps> = ({
  article,
  isReadOnly,
  onArticleChange,
}) => {
  const { t } = useTranslation();
  const [isExpanded, setIsExpanded] = useState(false);
  const { isSaving, rights, save } = useArticleProperties(
    article,
    onArticleChange
  );
  const { entityRules } = useEntityRules(EntityType.KNOWLEDGE_PAGE);
  const { isDomainRestricted, userDomains } = useDomainStore();
  const { domains = [], owners = [], reviewers = [] } = article;
  const getProps = (property: keyof typeof rights) => ({
    article,
    canEdit: rights[property] && !isReadOnly,
    isSaving,
    onSave: save,
  });

  return (
    <section
      aria-label={t('label.property-plural')}
      className={ARTICLE_PROPERTY.card}
      data-testid="article-properties">
      <dl className={ARTICLE_PROPERTY.list}>
        <PropertyItem
          hint={t('message.changes-who-can-see-article')}
          isEmpty={domains.length === 0}
          isSaving={isSaving}
          label={t('label.domain-plural')}
          renderPicker={
            getProps('domains').canEdit
              ? (getButton) => (
                  <DomainSelectableList
                    hasPermission
                    isClearable
                    multiple={entityRules.canAddMultipleDomains}
                    restrictedDomains={
                      isDomainRestricted ? userDomains : undefined
                    }
                    selectedDomain={domains}
                    onUpdate={(picked) =>
                      save({ domains: picked ? [picked].flat() : [] })
                    }>
                    {getButton()}
                  </DomainSelectableList>
                )
              : undefined
          }>
          {domains.map((domain) => (
            <span className={ARTICLE_PROPERTY.domain} key={domain.id}>
              <ArticleDomain size={14} />
              {getEntityName(domain)}
            </span>
          ))}
        </PropertyItem>
        <PropertyItem
          isEmpty={owners.length === 0}
          isSaving={isSaving}
          label={t('label.owner-plural')}
          renderPicker={
            getProps('owners').canEdit
              ? (getButton) => (
                  <UserTeamSelectableList
                    hasPermission
                    multiple={{
                      user: entityRules.canAddMultipleUserOwners,
                      team: entityRules.canAddMultipleTeamOwner,
                    }}
                    owner={owners}
                    placement="bottom start"
                    onUpdate={(picked = []) => save({ owners: picked })}>
                    {getButton()}
                  </UserTeamSelectableList>
                )
              : undefined
          }>
          <PropertyPeople people={owners} />
        </PropertyItem>
        <TierProperty {...getProps('tier')} />
        <CertificationProperty {...getProps('certification')} />
        {isExpanded && (
          <>
            <TagsProperty {...getProps('tags')} />
            <TermsProperty {...getProps('terms')} />
            <DataProductsProperty {...getProps('dataProducts')} />
            <PropertyItem
              isEmpty={reviewers.length === 0}
              isSaving={isSaving}
              label={t('label.reviewer-plural')}
              renderPicker={
                getProps('reviewers').canEdit
                  ? (getButton) => (
                      <UserTeamSelectableList
                        hasPermission
                        previewSelected
                        label={t('label.reviewer-plural')}
                        listHeight={200}
                        multiple={{ user: true, team: false }}
                        owner={reviewers}
                        placement="bottom start"
                        onUpdate={(picked = []) => save({ reviewers: picked })}>
                        {getButton()}
                      </UserTeamSelectableList>
                    )
                  : undefined
              }>
              <PropertyPeople people={reviewers} />
            </PropertyItem>
            <DataAssetsProperty {...getProps('dataAssets')} />
          </>
        )}
      </dl>
      <button
        aria-expanded={isExpanded}
        className={ARTICLE_PROPERTY.more}
        type="button"
        onClick={() => setIsExpanded(!isExpanded)}>
        {isExpanded
          ? t('label.show-less-lowercase')
          : t('label.show-count-more', { count: MORE_COUNT })}
        <ArticleOpen
          className={classNames({ 'tw:rotate-180': isExpanded })}
          size={14}
        />
      </button>
    </section>
  );
};

export default ArticleProperties;
