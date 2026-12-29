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
  ArticleAdd,
  ArticleEdit,
} from '@openmetadata/ui-core-components/icons';
import { FC, PropsWithChildren, ReactElement, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_PROPERTY } from './ArticlePage.styles';

interface PropertyItemProps {
  label: string;
  isEmpty: boolean;
  /** What an empty property says to someone who can not set it now. */
  emptyText?: string;
  /** What else setting it does, said by the button that opens its picker. */
  hint?: string;
  isSaving?: boolean;
  /** Puts the picker around the button that opens it. Unset for a property this person may not set. */
  renderPicker?: (
    getButton: (onClick?: () => void) => ReactElement
  ) => ReactNode;
}

/** One property of an article. A pencil beside its name, or "Add" in its place, opens its picker. */
const PropertyItem: FC<PropsWithChildren<PropertyItemProps>> = ({
  label,
  isEmpty,
  emptyText,
  hint,
  isSaving,
  renderPicker,
  children,
}) => {
  const { t } = useTranslation();
  const name = t(isEmpty ? 'label.add-entity' : 'label.edit-entity', {
    entity: label,
  });
  const picker = renderPicker?.((onClick) => (
    <Tooltip description={hint} title={name}>
      <button
        aria-haspopup="dialog"
        aria-label={name}
        className={isEmpty ? ARTICLE_PROPERTY.add : ARTICLE_PROPERTY.edit}
        disabled={isSaving}
        type="button"
        onClick={onClick}>
        {isEmpty ? (
          <>
            <ArticleAdd size={16} />
            {t('label.add')}
          </>
        ) : (
          <ArticleEdit size={14} />
        )}
      </button>
    </Tooltip>
  ));

  return (
    <div className={ARTICLE_PROPERTY.item} data-testid="article-property">
      <dt className={ARTICLE_PROPERTY.label}>
        <span>{label}</span>
        {!isEmpty && picker}
      </dt>
      <dd className={ARTICLE_PROPERTY.value}>
        {isEmpty
          ? picker ?? (
              <span className={ARTICLE_PROPERTY.none}>
                {emptyText ?? t('label.none')}
              </span>
            )
          : children}
      </dd>
    </div>
  );
};

export default PropertyItem;
