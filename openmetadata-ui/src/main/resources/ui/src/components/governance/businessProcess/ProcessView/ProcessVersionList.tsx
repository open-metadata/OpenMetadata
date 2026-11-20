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

import { Badge } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { DraftSummary } from '../../../../generated/api/data/businessProcessDraft';
import { getBusinessProcessVersions } from '../../../../rest/businessProcessAPI';
import { formatAgo } from '../../../../utils/BpmnDocumentUtils';
import { getVersionPath } from '../../../../utils/RouterUtils';
import { publishedVersions } from './ProcessView.utils';

interface ProcessVersionListProps {
  processId: string;
  fullyQualifiedName: string;
  /** the editor's draft when it holds changes no publish has; absent for viewers */
  draft?: DraftSummary;
  hasPublished: boolean;
}

const ROW =
  'tw:flex tw:items-center tw:gap-3 tw:rounded-[10px] tw:border tw:border-secondary tw:px-3 tw:py-2.5';

const Row = ({
  label,
  meta,
  tag,
}: {
  label: string;
  meta?: string;
  tag: string;
}) => (
  <>
    <span className="tw:min-w-14 tw:text-sm tw:font-semibold tw:text-primary">
      {label}
    </span>
    <span className="tw:flex-1 tw:text-[13px] tw:text-tertiary">{meta}</span>
    <Badge color="gray" size="sm" type="pill-color">
      {tag}
    </Badge>
  </>
);

/** The working draft, then every publish newest first; a publish opens its version page. */
const ProcessVersionList = ({
  processId,
  fullyQualifiedName,
  draft,
  hasPublished,
}: ProcessVersionListProps) => {
  const { t } = useTranslation();
  const { data: history } = useQuery({
    queryKey: ['businessProcessVersions', processId],
    queryFn: () => getBusinessProcessVersions(processId),
  });
  const versions = useMemo(
    () => (history ? publishedVersions(history) : []),
    [history]
  );

  return (
    <div
      className="tw:flex tw:flex-col tw:gap-4"
      data-testid="process-version-list">
      {draft && (
        <div className={ROW} data-testid="process-version-draft">
          <Row
            label={t('label.draft')}
            meta={t('label.edited-ago-by', {
              time: formatAgo(draft.savedAt, t),
              user: draft.savedBy,
            })}
            tag={
              hasPublished
                ? t('label.unpublished-changes')
                : t('label.not-published')
            }
          />
        </div>
      )}
      {versions.map(({ version, label, isLive, publishedAt, publishedBy }) => (
        <Link
          className={`${ROW} tw:outline-focus-ring tw:hover:border-utility-brand-300 tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2`}
          data-testid={`process-version-${label}`}
          key={version}
          to={getVersionPath(
            EntityType.BUSINESS_PROCESS,
            fullyQualifiedName,
            String(version)
          )}>
          <Row
            label={label}
            meta={
              publishedAt === undefined
                ? undefined
                : t('label.published-ago-by', {
                    time: formatAgo(publishedAt, t),
                    user: publishedBy,
                  })
            }
            tag={isLive ? t('label.published') : t('label.superseded')}
          />
        </Link>
      ))}
      {history && versions.length === 0 && !draft && (
        <span className="tw:text-[13px] tw:text-tertiary">
          {t('message.bpmn-not-published-yet')}
        </span>
      )}
    </div>
  );
};

export default ProcessVersionList;
