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
import { Box } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { MetricSettingsForm } from '../../../components/discovery/personal-space/Profile/tabs/platform-settings/MetricSettings';
import PageHeader from '../../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import { GlobalSettingsMenuCategory } from '../../../constants/GlobalSettings.constants';
import { getSettingPageEntityBreadCrumb } from '../../../utils/GlobalSettingsUtils';
import { getSettingPath } from '../../../utils/RouterUtils';

const MetricSettingsPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const pageTitle = t('label.metric-plural');

  return (
    <PageLayoutV1 pageTitle={pageTitle}>
      <Box
        className="page-container"
        data-testid="metric-settings-page"
        direction="col"
        gap={4}>
        <TitleBreadcrumb
          titleLinks={getSettingPageEntityBreadCrumb(
            GlobalSettingsMenuCategory.PREFERENCES,
            pageTitle
          )}
        />
        <PageHeader
          data={{
            header: pageTitle,
            subHeader: t('message.metric-settings-description'),
          }}
        />
        <MetricSettingsForm
          isPage
          showHint={false}
          onNavigate={() =>
            navigate(getSettingPath(GlobalSettingsMenuCategory.PREFERENCES))
          }
        />
      </Box>
    </PageLayoutV1>
  );
};

export default MetricSettingsPage;
