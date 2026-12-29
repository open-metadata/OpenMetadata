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
  Dialog,
  Modal,
  ModalOverlay,
} from '@openmetadata/ui-core-components';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import DomainSelect from '../../../common/DomainSelect/DomainSelect';

interface SetDomainModalProps {
  onClose: () => void;
  onSet: (domain: EntityReference) => void;
}

/** Picks the one domain that every selected article goes to. */
const SetDomainModal: FC<SetDomainModalProps> = ({ onClose, onSet }) => {
  const { t } = useTranslation();
  const { isDomainRestricted, userDomains } = useDomainStore();
  const [domain, setDomain] = useState<EntityReference>();

  return (
    <ModalOverlay isOpen onOpenChange={(isOpen) => !isOpen && onClose()}>
      <Modal>
        <Dialog
          data-testid="set-domain-modal"
          dividers="scroll"
          title={t('label.set-domain')}
          width={480}
          onClose={onClose}>
          <Dialog.Content>
            <DomainSelect
              label={t('label.domain')}
              placeholder={t('label.no-domain')}
              restrictedDomains={isDomainRestricted ? userDomains : undefined}
              selectedDomain={domain}
              onUpdate={(next) =>
                setDomain(Array.isArray(next) ? next[0] : next)
              }
            />
          </Dialog.Content>
          <Dialog.Footer>
            <Box className="tw:col-span-2" gap={3} justify="end">
              <Button color="secondary" size="sm" onPress={onClose}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                data-testid="set-domain-confirm"
                isDisabled={!domain}
                size="sm"
                onPress={() => domain && onSet(domain)}>
                {t('label.set-domain')}
              </Button>
            </Box>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default SetDomainModal;
