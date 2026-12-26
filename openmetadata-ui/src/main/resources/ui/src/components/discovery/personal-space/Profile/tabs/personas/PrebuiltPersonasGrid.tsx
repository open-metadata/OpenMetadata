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
  Badge,
  Box,
  Button,
  Card,
  FeaturedIcon,
  Grid,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import { Persona as PersonaIcon } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import NoDataPlaceholder from '../../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import type { PersonaView } from './Personas.types';
import { PREBUILT_PERSONA_APPS } from './prebuiltPersona.constants';
import { prebuiltPersonasQuery } from './prebuiltPersona.queries';

const CARD_HEIGHT = 136;

interface PrebuiltPersonasGridProps {
  onNavigate: (view: PersonaView) => void;
}

const PrebuiltPersonasGrid = ({ onNavigate }: PrebuiltPersonasGridProps) => {
  const { t } = useTranslation();
  const {
    data: personas = [],
    isLoading,
    isError,
    refetch,
  } = useQuery(prebuiltPersonasQuery);

  const openPersona = (persona: Persona) =>
    onNavigate({
      type: 'detail',
      fqn: persona.fullyQualifiedName ?? persona.name,
      name: getEntityName(persona),
    });

  if (!isLoading && personas.length === 0) {
    return (
      <Box
        className="tw:relative tw:min-h-64 tw:flex-1 tw:px-8"
        data-testid="prebuilt-personas-empty">
        {isError ? (
          <SomethingWentWrongPlaceholder onReload={() => void refetch()} />
        ) : (
          <NoDataPlaceholder
            icon={<PersonaIcon />}
            title={t('label.no-entity-found', {
              entity: t('label.persona-plural'),
            })}
          />
        )}
      </Box>
    );
  }

  return (
    <div
      className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-8 tw:pt-1 tw:pb-8"
      data-testid="prebuilt-personas">
      <Grid gap="4">
        {isLoading ? (
          <Grid.Item span={8}>
            <Skeleton height={CARD_HEIGHT} variant="rounded" />
          </Grid.Item>
        ) : (
          personas.map((persona) => {
            const app = PREBUILT_PERSONA_APPS[persona.name];

            return (
              <Grid.Item key={persona.id} span={8}>
                <Card
                  isClickable
                  className="tw:h-full"
                  data-testid={`prebuilt-persona-card-${persona.name}`}
                  size="sm"
                  variant="tile">
                  <Card.Content>
                    <Box direction="col" gap={4}>
                      <Box align="center" gap={3}>
                        <FeaturedIcon
                          color="brand"
                          icon={app?.icon ?? PersonaIcon}
                          shape="square"
                          size="md"
                          theme="light"
                        />
                        <Box className="tw:min-w-0 tw:flex-1" direction="col">
                          {/* Its ::after covers the card, so all of it opens. */}
                          <Button
                            className="tw:static tw:self-start tw:after:absolute tw:after:inset-0"
                            color="link-gray"
                            size="sm"
                            onPress={() => openPersona(persona)}>
                            <Typography size="text-sm" weight="semibold">
                              {getEntityName(persona)}
                            </Typography>
                          </Button>
                          {app && (
                            <Typography color="secondary" size="text-xs">
                              {t(app.labelKey)}
                            </Typography>
                          )}
                        </Box>
                        {persona.default && (
                          <Badge color="success" size="sm" type="color">
                            {t('label.default')}
                          </Badge>
                        )}
                        <Badge
                          color="gray"
                          data-testid="persona-user-count"
                          size="sm"
                          type="color">
                          {t('label.count-user', {
                            count: persona.userCount ?? 0,
                          })}
                        </Badge>
                      </Box>
                      <Typography
                        className="tw:min-h-10"
                        color="secondary"
                        ellipsis={{ rows: 2 }}
                        size="text-sm">
                        {persona.description}
                      </Typography>
                    </Box>
                  </Card.Content>
                </Card>
              </Grid.Item>
            );
          })
        )}
      </Grid>
    </div>
  );
};

export default PrebuiltPersonasGrid;
