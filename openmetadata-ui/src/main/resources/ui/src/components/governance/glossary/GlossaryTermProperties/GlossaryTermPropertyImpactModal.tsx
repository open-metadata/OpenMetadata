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
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { GlossaryTermPropertyImpactItem } from '../../../../utils/governance/glossary/GlossaryTermProperties.types';

interface GlossaryTermPropertyImpactModalProps {
  items: GlossaryTermPropertyImpactItem[];
  isSaving: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

const getTermName = (reference: EntityReference) =>
  reference.fullyQualifiedName ?? reference.name ?? reference.id;

const GlossaryTermPropertyImpactModal = ({
  items,
  isSaving,
  onConfirm,
  onCancel,
}: GlossaryTermPropertyImpactModalProps) => {
  const { t } = useTranslation();
  const messageKeys = {
    required: 'message.glossary-term-property-required-impact',
    inheritance: 'message.glossary-term-property-inheritance-impact',
  } as const;

  return (
    <ModalOverlay
      isOpen
      isDismissable={!isSaving}
      onOpenChange={(isOpen) => !isOpen && !isSaving && onCancel()}>
      <Modal>
        <Dialog
          showCloseButton
          dividers="scroll"
          title={t('label.confirm-your-change')}
          width={480}
          onClose={onCancel}>
          <Dialog.Content>
            <div
              className="tw:flex tw:flex-col tw:gap-4"
              data-testid="property-impact-confirmation">
              {items.map((item) => (
                <div className="tw:flex tw:flex-col tw:gap-2" key={item.kind}>
                  <Typography data-testid={`property-impact-${item.kind}`}>
                    {t(messageKeys[item.kind], { count: item.count })}
                  </Typography>
                  <ul className="tw:m-0 tw:list-disc tw:pl-5">
                    {item.sample.map((reference) => (
                      <li key={reference.id}>
                        <Typography as="span" color="secondary" size="text-sm">
                          {getTermName(reference)}
                        </Typography>
                      </li>
                    ))}
                  </ul>
                  {item.count > item.sample.length && (
                    <Typography color="secondary" size="text-xs">
                      {t('label.and-count-more', {
                        count: item.count - item.sample.length,
                      })}
                    </Typography>
                  )}
                </div>
              ))}
            </div>
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              data-testid="property-impact-cancel"
              isDisabled={isSaving}
              onPress={onCancel}>
              {t('label.cancel')}
            </Button>
            <Button
              data-testid="property-impact-confirm"
              isLoading={isSaving}
              onPress={onConfirm}>
              {t('label.confirm')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default GlossaryTermPropertyImpactModal;
