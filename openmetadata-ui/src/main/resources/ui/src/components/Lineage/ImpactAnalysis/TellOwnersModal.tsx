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
  Alert,
  Box,
  Checkbox,
  SimpleModal,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ENTITY_URL_MAP,
  type EntityUrlMapType,
} from '../../../constants/Feeds.constants';
import type { ImpactOwner } from '../../../generated/api/lineage/impactOwners';
import type { LineageQuery } from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import { createConversation } from '../../../rest/conversationsAPI';
import { lineageOwnersQuery } from '../../../rest/queries/lineageQuery';
import {
  createTask,
  TaskCategory,
  TaskEntityType,
} from '../../../rest/tasksAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityFeedLink } from '../../../utils/EntityPureUtils';
import { buildMentionLink } from '../../../utils/FeedUtilsPure';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import Loader from '../../common/Loader/Loader';

export type TellOwnersBy = 'message' | 'task';

/**
 * The chat shows a link with an @ as a mention, and tells the mentioned person.
 * It goes by name, as the chat's own mentions do: a full name with a dot in it
 * is quoted, and the quotes would show.
 */
const mention = (owner: EntityReference) =>
  `[@${getEntityName(owner)}](${buildMentionLink(
    ENTITY_URL_MAP[owner.type as EntityUrlMapType],
    owner.name ?? owner.fullyQualifiedName ?? ''
  )})`;

interface TellOwnersModalProps {
  by?: TellOwnersBy;
  asset: EntityReference;
  query: LineageQuery;
  /** Opens this analysis. Each owner sees in it what their own permissions allow. */
  link: string;
  onClose: () => void;
}

/**
 * Tells the owners of the affected assets, by one message that mentions them or
 * by a task for each. Neither names an asset, only how many and the link: an
 * owner may not be allowed to see all of them.
 */
const TellOwnersModal = ({
  by,
  asset,
  query,
  link,
  onClose,
}: TellOwnersModalProps) => {
  const { t } = useTranslation();
  const [chosen, setChosen] = useState<string[]>([]);
  const [note, setNote] = useState('');
  const [isSending, setIsSending] = useState(false);
  const { data, isLoading, isError } = useQuery({
    ...lineageOwnersQuery(query),
    enabled: Boolean(by),
  });
  const owners = useMemo(() => data?.data ?? [], [data]);

  useEffect(() => setChosen(owners.map(({ owner }) => owner.id)), [owners]);

  const about = getEntityFeedLink(asset.type, asset.fullyQualifiedName);
  const recipients = owners.filter(({ owner }) => chosen.includes(owner.id));
  const linkText = `[${t('label.impact-analysis')}](${link})`;

  const sendMessage = () =>
    createConversation({
      about,
      message: [
        note,
        ...recipients.map(
          ({ owner, assets }) =>
            `${mention(owner)}: ${t('message.impact-your-assets', {
              count: assets ?? 0,
            })}`
        ),
        linkText,
      ]
        .filter(Boolean)
        .join('\n\n'),
    });

  const openTask = ({ owner, assets }: ImpactOwner) =>
    createTask({
      about,
      category: TaskCategory.Custom,
      type: TaskEntityType.CustomTask,
      displayName: t('message.impact-task-title', {
        name: getEntityName(asset),
      }),
      description: [
        note,
        t('message.impact-your-assets', { count: assets ?? 0 }),
        linkText,
      ]
        .filter(Boolean)
        .join('\n\n'),
      assignees: [owner.fullyQualifiedName ?? owner.name ?? ''],
    });

  const send = async () => {
    setIsSending(true);
    const sent = await Promise.allSettled(
      by === 'task' ? recipients.map(openTask) : [sendMessage()]
    );
    setIsSending(false);
    const failed = sent.filter(({ status }) => status === 'rejected').length;
    if (failed > 0) {
      showErrorToast(
        t('message.count-of-total-failing', {
          count: failed,
          total: sent.length,
        })
      );
    } else {
      showSuccessToast(
        t('server.create-entity-success', {
          entity:
            by === 'task' ? t('label.task-plural') : t('label.conversation'),
        })
      );
      setNote('');
      onClose();
    }
  };

  return (
    <SimpleModal
      data-testid="tell-owners"
      isOkDisabled={recipients.length === 0}
      isOkLoading={isSending}
      isOpen={Boolean(by)}
      okText={t('label.send')}
      title={
        by === 'task'
          ? t('label.open-task-plural')
          : t('label.impact-notify-owners')
      }
      width={520}
      onCancel={onClose}
      onOk={() => void send()}>
      <Box direction="col" gap={4}>
        {isLoading ? <Loader /> : null}
        {isError ? (
          <Alert variant="error">{t('server.unexpected-error')}</Alert>
        ) : null}
        <Box className="tw:max-h-60 tw:overflow-y-auto" direction="col" gap={2}>
          {owners.map(({ owner, assets }) => (
            <Checkbox
              data-testid={`owner-${owner.name}`}
              isSelected={chosen.includes(owner.id)}
              key={owner.id}
              label={`${getEntityName(owner)} (${assets ?? 0})`}
              onChange={(isChosen) =>
                setChosen(
                  isChosen
                    ? [...chosen, owner.id]
                    : chosen.filter((id) => id !== owner.id)
                )
              }
            />
          ))}
        </Box>
        {data?.withoutOwner ? (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.impact-without-owner', { count: data.withoutOwner })}
          </Typography>
        ) : null}
        <TextArea
          aria-label={t('label.note')}
          data-testid="tell-owners-note"
          rows={3}
          value={note}
          onChange={setNote}
        />
      </Box>
    </SimpleModal>
  );
};

export default TellOwnersModal;
