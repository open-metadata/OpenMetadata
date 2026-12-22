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
import { Box } from '@openmetadata/ui-core-components';

import classNames from 'classnames';
import { isNil } from 'lodash';
import { useEffect } from 'react';
import { useAnalytics } from 'use-analytics';
import { useLimitStore } from '../../context/LimitsProvider/useLimitsStore';
import { useAppConfigurations } from '../../hooks/useAppConfigurations';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import applicationRoutesClass from '../../utils/ApplicationRoutesClassBase';
import { isNewLayoutRoute } from '../../utils/LayoutUtils';
import AppSidebar from '../AppSidebar/AppSidebar.component';
import { LimitBanner } from '../common/LimitBanner/LimitBanner';
import NavBar from '../NavBar/NavBar';
import applicationsClassBase from '../Settings/Applications/AppDetails/ApplicationsClassBase';
import './app-container.less';

const AppContainer = () => {
  const location = useCustomLocation();
  const analytics = useAnalytics();
  const AuthenticatedRouter = applicationRoutesClass.getRouteElements();
  const ApplicationExtras = applicationsClassBase.getApplicationExtension();
  const { isAuthenticated } = useApplicationStore();

  const { bannerDetails } = useLimitStore();

  const renderNavBar = () => {
    if (isNewLayoutRoute(location.pathname)) {
      return null;
    }

    return <NavBar />;
  };

  useAppConfigurations();

  useEffect(() => {
    const { pathname } = location;

    if (pathname !== '/' && !isNil(analytics)) {
      analytics.page();
    }
  }, [location.pathname, analytics]);

  return (
    <Box className="tw:min-h-0 tw:min-w-0 tw:flex-1" direction="col">
      <LimitBanner />
      <Box
        className={classNames('app-container', {
          ['extra-banner']: Boolean(bannerDetails),
        })}
        direction="row">
        {/* Render left side navigation */}
        <AppSidebar />

        {/* Render main content */}
        <Box className="tw:min-w-0 tw:flex-1" direction="col">
          {/* Render Appbar */}
          {applicationRoutesClass.isProtectedRoute(location.pathname) &&
          isAuthenticated
            ? renderNavBar()
            : null}

          {/* Render main content */}
          <main className="tw:min-h-0 tw:flex-1">
            <AuthenticatedRouter />
            {ApplicationExtras && <ApplicationExtras />}
          </main>
        </Box>
      </Box>
    </Box>
  );
};

export default AppContainer;
