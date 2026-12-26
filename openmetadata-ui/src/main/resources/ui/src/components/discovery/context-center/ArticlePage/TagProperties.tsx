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
import { ArticleTag } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getTierTags } from '../../../../utils/TablePureUtils';
import { getFilterTags } from '../../../../utils/TableTags/TableTags.utils';
import ClassificationTagPicker from '../../../common/ClassificationTagPicker/ClassificationTagPicker';
import GlossaryTermPicker from '../../../common/GlossaryTermPicker/GlossaryTermPicker';
import TierCard from '../../../common/TierCard/TierCard';
import { ArticlePropertyProps } from './ArticlePage.types';
import { replaceTags, replaceTier } from './articleProperties.utils';
import PropertyChips from './PropertyChips';
import PropertyItem from './PropertyItem';

const toChip = (tag: TagLabel) => ({
  key: tag.tagFQN,
  name: getEntityName(tag),
});

export const TagsProperty: FC<ArticlePropertyProps> = ({
  article: { tags = [] },
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const shown = getFilterTags(tags).Classification;

  return (
    <PropertyItem
      isEmpty={shown.length === 0}
      isSaving={isSaving}
      label={t('label.tag-plural')}
      renderPicker={
        canEdit
          ? (getButton) => (
              <ClassificationTagPicker
                commitMode="staged"
                data-testid="classification-tag-picker"
                renderTrigger={({ toggle }) => getButton(toggle)}
                value={shown}
                onChange={(picked) =>
                  void onSave({
                    tags: replaceTags(tags, 'Classification', picked),
                  })
                }
              />
            )
          : undefined
      }>
      <PropertyChips Icon={ArticleTag} values={shown.map(toChip)} />
    </PropertyItem>
  );
};

export const TermsProperty: FC<ArticlePropertyProps> = ({
  article: { tags = [] },
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const shown = getFilterTags(tags).Glossary;

  return (
    <PropertyItem
      isEmpty={shown.length === 0}
      isSaving={isSaving}
      label={t('label.glossary-term-plural')}
      renderPicker={
        canEdit
          ? (getButton) => (
              <GlossaryTermPicker
                commitMode="staged"
                data-testid="glossary-term-picker"
                renderTrigger={({ toggle }) => getButton(toggle)}
                value={shown}
                onChange={(picked) =>
                  void onSave({ tags: replaceTags(tags, 'Glossary', picked) })
                }
              />
            )
          : undefined
      }>
      <PropertyChips values={shown.map(toChip)} />
    </PropertyItem>
  );
};

export const TierProperty: FC<ArticlePropertyProps> = ({
  article: { tags = [] },
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const tier = getTierTags(tags);

  return (
    <PropertyItem
      isEmpty={!tier}
      isSaving={isSaving}
      label={t('label.tier')}
      renderPicker={
        canEdit
          ? (getButton) => (
              <TierCard
                currentTier={tier?.tagFQN}
                updateTier={(picked) =>
                  onSave({ tags: replaceTier(tags, picked) })
                }>
                {getButton()}
              </TierCard>
            )
          : undefined
      }>
      <PropertyChips Icon={ArticleTag} values={tier ? [toChip(tier)] : []} />
    </PropertyItem>
  );
};
