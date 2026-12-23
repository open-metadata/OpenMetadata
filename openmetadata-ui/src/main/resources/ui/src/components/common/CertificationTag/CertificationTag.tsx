/*
 *  Copyright 2024 Collate.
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
import { Tooltip, Typography } from '@openmetadata/ui-core-components';
import { Icon } from '@openmetadata/ui-core-components/icon';
import { Certification } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useMemo } from 'react';
import { Link } from 'react-router-dom';
import { AssetCertification } from '../../../generated/entity/data/table';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getClassificationTagPath } from '../../../utils/RouterUtils';
import { getTagTooltip } from '../../../utils/TagsUtils';

const CertificationTag = ({
  certification,
  showName = false,
}: {
  certification: AssetCertification;
  showName?: boolean;
}) => {
  const imageItem = useMemo(() => {
    const iconURL = certification.tagLabel.style?.iconURL;
    const name = getEntityName(certification.tagLabel);
    const defaultIconSize = 16;

    return (
      <Icon
        alt={`certification: ${name}`}
        fallback={
          <Certification
            className="tw:text-fg-secondary"
            size={defaultIconSize}
          />
        }
        iconValue={iconURL}
        imageClassName="tw:h-3.5 tw:w-3.5"
        size={defaultIconSize}
      />
    );
  }, [certification.tagLabel]);

  const certificationRender = useMemo(() => {
    const name = getEntityName(certification.tagLabel);
    const actualName = certification.tagLabel.name ?? '';
    const tagLink = getClassificationTagPath(certification.tagLabel.tagFQN);

    const tagStyle = showName
      ? {
          padding: '2px 6px',
        }
      : {};

    return (
      <Tooltip
        excludeTriggerFromTabOrder
        title={getTagTooltip(name, certification.tagLabel.description)}
        triggerClassName="tw:inline-flex tw:w-fit">
        <Link
          className={classNames('d-flex items-center tw:leading-0', {
            'certification-tag-with-name gap-1 tw:w-fit tw:rounded-2xl':
              showName,
          })}
          data-testid={`certification-${certification.tagLabel.tagFQN}`}
          style={tagStyle}
          to={tagLink}>
          {imageItem}
          {showName && (
            <Typography
              // The outer tooltip already shows the full name; a nested one
              // would steal its hover.
              ellipsis
              className={classNames(
                'text-sm font-medium certification-text tw:max-w-30',
                {
                  [`${actualName.toLowerCase()}`]: Boolean(actualName),
                }
              )}>
              {name}
            </Typography>
          )}
        </Link>
      </Tooltip>
    );
  }, [certification, imageItem, showName]);

  return certificationRender;
};

export default CertificationTag;
