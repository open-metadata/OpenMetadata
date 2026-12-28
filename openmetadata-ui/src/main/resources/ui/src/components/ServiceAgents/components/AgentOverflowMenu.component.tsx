/*
 *  Copyright 2025 Collate.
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

import { Dropdown } from '@openmetadata/ui-core-components';
import { FC, Key, useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import Loader from '../../common/Loader/Loader';
import { AgentActionPermissions, AgentStatus } from '../AgentsPage.interface';
import { isAgentActive, NO_AGENT_PERMISSIONS } from '../utils/agents.utils';

interface AgentOverflowMenuProps {
  allowedActions?: string[];
  /**
   * Every item in this menu reaches the pipeline service, so the whole menu closes down when it
   * is unreachable rather than each item failing on click.
   */
  isDisabled?: boolean;
  permissions?: AgentActionPermissions;
  status: AgentStatus;
  enabled?: boolean;
  /** False offers Deploy in place of Re-deploy: there is nothing deployed to redo. */
  deployed?: boolean;
  /** Offers to copy the service connection's filters onto the agent. */
  filtersDifferFromConnection?: boolean;
  onAction: (action: string) => void | Promise<void>;
}

interface MenuItem {
  danger?: boolean;
  id: string;
  label: string;
  testId: string;
}

const renderPendingIcon = (isPending: boolean) =>
  isPending ? <Loader size="x-small" /> : null;

const AgentOverflowMenu: FC<AgentOverflowMenuProps> = ({
  allowedActions,
  deployed,
  enabled,
  filtersDifferFromConnection,
  isDisabled,
  onAction,
  permissions = NO_AGENT_PERMISSIONS,
  status,
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const [pendingAction, setPendingAction] = useState<string | null>(null);
  // react-aria closes the menu synchronously in the same press handler that
  // fires `onAction`, so a state update would land too late to block it.
  const pendingActionRef = useRef<string | null>(null);
  const isActive = isAgentActive(status);

  const handleOpenChange = useCallback((open: boolean) => {
    if (open || !pendingActionRef.current) {
      setIsOpen(open);
    }
  }, []);

  const handleAction = useCallback(
    (key: Key) => {
      const action = String(key);
      const result = onAction(action);

      if (result instanceof Promise) {
        const settle = () => {
          pendingActionRef.current = null;
          setPendingAction(null);
          setIsOpen(false);
        };
        pendingActionRef.current = action;
        setPendingAction(action);
        void result.then(settle, settle);
      } else {
        setIsOpen(false);
      }
    },
    [onAction]
  );

  // `enabled` defaults to true in the IngestionPipeline schema, so an absent
  // flag means the agent is running and only an explicit false means paused.
  const pauseResumeOption: MenuItem =
    enabled === false
      ? { id: 'resume', label: t('label.resume'), testId: 'resume-button' }
      : { id: 'pause', label: t('label.pause'), testId: 'pause-button' };

  const allItems: MenuItem[] = [
    pauseResumeOption,
    ...(isActive
      ? [{ id: 'kill', label: t('label.kill-run'), testId: 'kill-button' }]
      : [
          deployed === false
            ? {
                id: 'deploy',
                label: t('label.deploy'),
                testId: 'deploy-button',
              }
            : {
                id: 'redeploy',
                label: t('label.re-deploy-sentence'),
                testId: 're-deploy-button',
              },
        ]),
    {
      id: 'edit',
      label: t('label.edit-configuration'),
      testId: 'edit-button',
    },
    ...(filtersDifferFromConnection
      ? [
          {
            id: 'apply-connection-filters',
            label: t('label.apply-connection-filter-plural'),
            testId: 'apply-connection-filters-button',
          },
        ]
      : []),
    {
      danger: true,
      id: 'delete',
      label: t('label.delete-agent'),
      testId: 'delete-button',
    },
  ];

  const PERMISSION_BY_ITEM: Record<string, boolean> = {
    run: permissions.trigger,
    deploy: permissions.edit,
    redeploy: permissions.edit,
    'apply-connection-filters': permissions.edit,
    edit: permissions.edit,
    kill: permissions.edit,
    pause: permissions.edit,
    resume: permissions.edit,
    delete: permissions.delete,
  };

  const items = allItems.filter(
    (item) =>
      (allowedActions?.includes(item.id) ?? true) && PERMISSION_BY_ITEM[item.id]
  );

  if (items.length === 0) {
    return null;
  }

  return (
    <Dropdown.Root isOpen={isOpen} onOpenChange={handleOpenChange}>
      <Dropdown.DotsButton
        aria-label={t('label.more-action-plural')}
        data-testid="more-actions"
        isDisabled={isDisabled}
      />
      <Dropdown.Popover data-testid="actions-dropdown">
        <Dropdown.Menu onAction={handleAction}>
          {items.map((item) => (
            <Dropdown.Item
              data-testid={item.testId}
              icon={() => renderPendingIcon(pendingAction === item.id)}
              id={item.id}
              isDisabled={Boolean(pendingAction)}
              key={item.id}
              textValue={item.label}>
              <span className={item.danger ? 'tw:text-error-primary' : ''}>
                {item.label}
              </span>
            </Dropdown.Item>
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default AgentOverflowMenu;
