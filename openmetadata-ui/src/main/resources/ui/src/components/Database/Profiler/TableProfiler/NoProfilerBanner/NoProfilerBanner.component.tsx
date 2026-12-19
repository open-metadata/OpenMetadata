/*
 *  Copyright 2023 Collate.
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
import { FeaturedIcon, Tooltip } from '@openmetadata/ui-core-components';
import {
  ArrowRight,
  RunProfiler,
} from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import documentationLinksClassBase from '../../../../../utils/DocumentationLinksClassBase';

const NoProfilerBanner = () => {
  const { t } = useTranslation();
  const profilerDocsLink =
    documentationLinksClassBase.getDocsURLS()
      .DATA_QUALITY_PROFILER_WORKFLOW_DOCS;

  return (
    <div
      className="tw:flex tw:items-center tw:gap-4 tw:rounded-xl tw:bg-secondary tw:p-4"
      data-testid="no-profiler-placeholder">
      <FeaturedIcon
        color="gray"
        icon={RunProfiler}
        radius="lg"
        shape="square"
        size="md"
        theme="modern"
      />

      <div className="tw:grow">
        <p
          className="tw:text-sm tw:font-semibold tw:text-primary"
          data-testid="profiler-title">
          {t('message.no-profiler-title')}
        </p>
        <p
          className="tw:text-xs tw:text-secondary"
          data-testid="profiler-description">
          {t('message.no-profiler-message')}
        </p>
      </div>

      <div className="tw:flex tw:shrink-0 tw:items-center tw:justify-end">
        <Tooltip title={t('label.learn-more')}>
          <a
            className="tw:font-semibold tw:text-brand-600 tw:flex tw:items-center tw:gap-1"
            data-testid="documentation-link"
            href={profilerDocsLink}
            rel="noreferrer"
            target="_blank">
            {t('label.learn-more')} <ArrowRight className="tw:size-4" />
          </a>
        </Tooltip>
      </div>
    </div>
  );
};

export default NoProfilerBanner;
