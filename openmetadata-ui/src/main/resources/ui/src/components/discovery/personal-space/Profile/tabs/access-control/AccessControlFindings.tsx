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

import {
  Box,
  Button,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import { AccessControlView } from './AccessControl.types';
import { findings, loadPolicies, loadRoles } from './AccessList.utils';

export function AccessControlFindings({
  onNavigate,
}: {
  onNavigate: (view: AccessControlView) => void;
}) {
  const { t } = useTranslation();
  const [items, setItems] = useState<ReturnType<typeof findings>>([]);
  useEffect(() => {
    const controller = new AbortController();
    Promise.all([loadPolicies(controller.signal), loadRoles(controller.signal)])
      .then(([policies, roles]) => {
        if (!controller.signal.aborted) {
          setItems(findings(policies, roles));
        }
      })
      .catch((err: AxiosError) => {
        if (!controller.signal.aborted) {
          showErrorToast(err);
        }
      });

    return () => controller.abort();
  }, []);
  if (!items.length) {
    return null;
  }

  return (
    <Box className="tw:px-8 tw:pb-8" direction="col">
      <Card size="sm" variant="muted">
        <Card.Header title={t('label.access-worth-look')} />
        <Card.Content>
          <Box direction="col" gap={3}>
            {items.map(({ policy, key }) => (
              <Box
                align="center"
                gap={2}
                justify="between"
                key={key + policy.id}
                wrap="wrap">
                <Typography size="text-sm">{t(key)}</Typography>
                <Button
                  color="link-color"
                  size="sm"
                  onPress={() =>
                    onNavigate({
                      type: 'policies-detail',
                      fqn: policy.fullyQualifiedName ?? policy.name,
                      name: getEntityName(policy),
                    })
                  }>
                  {getEntityName(policy)}
                </Button>
              </Box>
            ))}
          </Box>
        </Card.Content>
      </Card>
    </Box>
  );
}
