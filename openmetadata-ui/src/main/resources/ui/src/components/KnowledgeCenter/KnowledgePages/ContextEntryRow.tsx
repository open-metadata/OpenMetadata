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

import { Grid, Typography } from '@openmetadata/ui-core-components';
import { FC } from 'react';
import { Link } from 'react-router-dom';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import { ContextEntryRowProps } from './ContextEntryRow.interface';

/** One linked article, quick link or document in an asset's Context Center card. */
const ContextEntryRow: FC<ContextEntryRowProps> = ({
  icon,
  label,
  to,
  target = '_self',
  isLast,
  dataTestId,
  linkDataTestId,
}) => (
  <Grid
    className={`layout-row layout-grid ${isLast ? '' : 'm-b-sm'}`}
    data-testid={dataTestId}
    style={{ ...getLayoutGutter(0, 4) }}>
    <Grid.Item className="layout-column d-flex items-center gap-2" span={24}>
      <span>{icon}</span>
      <Link
        className="no-underline w-max-95 truncate"
        data-testid={linkDataTestId}
        target={target}
        to={to}>
        <Typography
          className="article-header"
          ellipsis={{ tooltip: true, excludeTriggerFromTabOrder: true }}>
          {label}
        </Typography>
      </Link>
    </Grid.Item>
  </Grid>
);

export default ContextEntryRow;
