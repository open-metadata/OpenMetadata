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

import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import DomainSelect from '../../../common/DomainSelect/DomainSelect';
import { DomainSelectTrigger } from '../../../common/DomainSelect/DomainSelectTrigger';
import { NEW_ARTICLE_STYLES } from './NewArticle.styles';

interface ArticleDomainProps {
  domain?: EntityReference;
  /** Set where the article goes under another page, whose domain it takes. */
  isFixed: boolean;
  onChange: (domain?: EntityReference) => void;
}

/** Which domain a new article belongs to, and who sees it because of that. */
const ArticleDomain: FC<ArticleDomainProps> = ({
  domain,
  isFixed,
  onChange,
}) => {
  const { t } = useTranslation();
  const { isDomainRestricted, userDomains } = useDomainStore();
  const name = domain ? getEntityName(domain) : t('label.no-domain');

  return (
    <div className={NEW_ARTICLE_STYLES.domainRow}>
      <span className={NEW_ARTICLE_STYLES.domainLabel}>
        {t('label.domain')}
      </span>
      <DomainSelect
        disabled={isFixed}
        renderTrigger={({ toggle }) => (
          <DomainSelectTrigger disabled={isFixed} toggle={toggle}>
            <button
              aria-label={`${t('label.domain')}: ${name}`}
              className={NEW_ARTICLE_STYLES.domainPicker}
              data-testid="article-domain"
              disabled={isFixed}
              type="button">
              {name}
              {!isFixed && <ChevronDown size={14} />}
            </button>
          </DomainSelectTrigger>
        )}
        restrictedDomains={isDomainRestricted ? userDomains : undefined}
        selectedDomain={domain}
        triggerVariant="button"
        onUpdate={(next) => onChange(Array.isArray(next) ? next[0] : next)}
      />
      <span className={NEW_ARTICLE_STYLES.domainNote}>
        {domain
          ? t('message.only-people-in-domain-will-see-it')
          : t('message.everyone-will-see-it')}
      </span>
    </div>
  );
};

export default ArticleDomain;
