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

import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_TEMPLATES } from './NewArticle.constants';
import { NEW_ARTICLE_STYLES } from './NewArticle.styles';
import { ArticleTemplate } from './NewArticle.types';

interface ArticleTemplatesProps {
  isDisabled: boolean;
  onPick: (template: ArticleTemplate) => void;
}

const ArticleTemplates: FC<ArticleTemplatesProps> = ({
  isDisabled,
  onPick,
}) => {
  const { t } = useTranslation();

  return (
    <div className={NEW_ARTICLE_STYLES.templates}>
      {ARTICLE_TEMPLATES.map((template) => (
        <button
          className={NEW_ARTICLE_STYLES.template}
          data-testid={`article-template-${template.id}`}
          disabled={isDisabled}
          key={template.id}
          type="button"
          onClick={() => onPick(template)}>
          <span className={NEW_ARTICLE_STYLES.templateIcon}>
            <template.icon size={18} />
          </span>
          <span className={NEW_ARTICLE_STYLES.templateName}>
            {t(template.label)}
          </span>
          <span className={NEW_ARTICLE_STYLES.templateText}>
            {t(template.description)}
          </span>
        </button>
      ))}
    </div>
  );
};

export default ArticleTemplates;
