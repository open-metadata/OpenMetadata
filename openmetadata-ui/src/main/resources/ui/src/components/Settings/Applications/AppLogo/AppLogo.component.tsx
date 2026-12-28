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
import applicationsClassBase from '../AppDetails/ApplicationsClassBase';

/** The app's full-colour core icon, or its glyph on a neutral tile when it has none. */
const AppLogo = ({ appName }: { appName: string }) => {
  const ColoredIcon = applicationsClassBase.getAppColoredIcon(appName);
  if (ColoredIcon) {
    return <ColoredIcon className="tw:size-16 tw:shrink-0" />;
  }
  const Icon = applicationsClassBase.getAppIcon(appName);

  return (
    <Box
      align="center"
      className="tw:size-16 tw:shrink-0 tw:rounded-xl tw:bg-secondary"
      data-testid="app-logo-fallback"
      justify="center">
      <Icon className="tw:size-8 tw:text-fg-secondary" />
    </Box>
  );
};

export default AppLogo;
