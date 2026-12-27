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
import { TagLabel } from '../../../../generated/type/tagLabel';
import TagSuggestion from '../../../common/TagSuggestion/TagSuggestion';

interface AddTagsModalProps {
  onClose: () => void;
  onAdd: (tags: TagLabel[]) => void;
}

/** Picks the tags that every selected article gets. */
const AddTagsModal: FC<AddTagsModalProps> = ({ onAdd, onClose }) => {
  const { t } = useTranslation();
  const [tags, setTags] = useState<TagLabel[]>([]);

  return (
    <ModalOverlay isOpen onOpenChange={(isOpen) => !isOpen && onClose()}>
      <Modal>
        <Dialog
          data-testid="add-tags-modal"
          dividers="scroll"
          title={t('label.add-entity', { entity: t('label.tag-plural') })}
          width={480}
          onClose={onClose}>
          <Dialog.Content>
            <TagSuggestion
              label={t('label.tag-plural')}
              value={tags}
              onChange={setTags}
            />
          </Dialog.Content>
          <Dialog.Footer>
            <Box className="tw:col-span-2" gap={3} justify="end">
              <Button color="secondary" size="sm" onPress={onClose}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                data-testid="add-tags-confirm"
                isDisabled={tags.length === 0}
                size="sm"
                onPress={() => onAdd(tags)}>
                {t('label.add')}
              </Button>
            </Box>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default AddTagsModal;
