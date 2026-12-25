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

import { ArticleCertified } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { updateCertificationTag } from '../../../../utils/TagsPureUtils';
import Certification from '../../../Certification/Certification.component';
import { ARTICLE_CERTIFICATION, ARTICLE_PROPERTY } from './ArticlePage.styles';
import { ArticlePropertyProps } from './ArticlePage.types';
import PropertyItem from './PropertyItem';

const CertificationProperty: FC<ArticlePropertyProps> = ({
  article: { certification },
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const label = certification?.tagLabel;

  return (
    <PropertyItem
      isEmpty={!label}
      isSaving={isSaving}
      label={t('label.certification')}
      renderPicker={
        canEdit
          ? (getButton) => (
              <Certification
                permission
                currentCertificate={label?.tagFQN}
                onCertificationUpdate={(picked) =>
                  onSave({ certification: updateCertificationTag(picked) })
                }>
                {getButton()}
              </Certification>
            )
          : undefined
      }>
      <span className={ARTICLE_PROPERTY.certified}>
        <ArticleCertified
          className={
            ARTICLE_CERTIFICATION[label?.tagFQN ?? ''] ??
            'tw:text-article-text-muted'
          }
          size={18}
        />
        {getEntityName(label)}
      </span>
    </PropertyItem>
  );
};

export default CertificationProperty;
