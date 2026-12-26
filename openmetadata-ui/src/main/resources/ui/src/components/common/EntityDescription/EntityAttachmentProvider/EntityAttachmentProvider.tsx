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
import type { EditorView } from '@tiptap/pm/view';
import { AxiosError } from 'axios';
import { isString, isUndefined, noop } from 'lodash';
import {
  createContext,
  MutableRefObject,
  ReactNode,
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { FileType } from '../../../BlockEditor/BlockEditor.interface';
import imageClassBase from '../../../BlockEditor/Extensions/image/ImageClassBase';
import { ENDS_UPLOAD } from './EntityAttachmentProvider.constants';

export interface EntityAttachmentType {
  entityType: EntityType;
  entityFqn?: string;
  handleFileUpload: (
    file: File,
    view: EditorView,
    pos: number,
    showInlineAlert?: boolean
  ) => Promise<void>;
  errorMessage?: string;
  handleErrorMessage: (error?: string) => void;
  allowImageUpload: boolean;
  allowFileUpload: boolean;
  isPopoverOpenRef: MutableRefObject<boolean>;
  setPopoverOpen: (open: boolean) => void;
}

interface EntityAttachmentProps {
  children: ReactNode;
  entityType: EntityType;
  entityFqn?: string;
  allowFileUpload?: boolean;
  /** False for someone the server would refuse, who can still add an image by its address. */
  canUploadImages?: boolean;
}

const findTempNodePosition = (view: EditorView, file: File): number => {
  let tempNodePos = -1;
  view.state.doc.descendants((node, pos) => {
    if (node.attrs.isUploading && node.attrs.tempFile === file) {
      tempNodePos = pos;
    }
  });

  return tempNodePos;
};

const EntityAttachmentContext = createContext<EntityAttachmentType>(
  {} as EntityAttachmentType
);

export const useEntityAttachment = () => useContext(EntityAttachmentContext);

export const EntityAttachmentProvider = ({
  children,
  entityType,
  entityFqn,
  allowFileUpload = false,
  canUploadImages = true,
}: EntityAttachmentProps) => {
  const { t } = useTranslation();
  const { onImageUpload, allowImageUpload } = useMemo(() => {
    const props =
      imageClassBase.getBlockEditorAttachmentProps(entityType) ?? {};

    return {
      onImageUpload: props.onImageUpload ?? noop,
      allowImageUpload: canUploadImages && (props.allowImageUpload ?? false),
    };
  }, [canUploadImages, entityType]);
  const [errorMessage, setErrorMessage] = useState<string>();
  const isPopoverOpenRef = useRef<boolean>(false);

  const handleErrorMessage = useCallback((error?: string) => {
    setErrorMessage(error);
  }, []);

  const setPopoverOpen = useCallback((open: boolean) => {
    isPopoverOpenRef.current = open;
  }, []);

  const handleUploadError = useCallback(
    (
      view: EditorView,
      file: File,
      error: unknown,
      showInlineAlert?: boolean
    ) => {
      const errorMessage = (error as AxiosError<{ message: string }>).response
        ?.data?.message;

      // Get the current state for error handling
      const currentState = view.state;
      const currentTr = currentState.tr;

      const tempNodePos = findTempNodePosition(view, file);

      if (tempNodePos !== -1) {
        // Remove the temporary node on error
        currentTr.delete(tempNodePos, tempNodePos + 1);
        view.dispatch(currentTr.setMeta(ENDS_UPLOAD, true));
      }

      const hasErrorMessage =
        !isUndefined(errorMessage) && isString(errorMessage);
      const inlineErrorMessage = hasErrorMessage
        ? errorMessage
        : t('label.failed-to-upload-file');

      showInlineAlert
        ? setErrorMessage(inlineErrorMessage)
        : showErrorToast(error as AxiosError, t('label.failed-to-upload-file'));
    },
    [t]
  );

  // Handle file upload logic
  const handleFileUpload = useCallback(
    async (
      file: File,
      view: EditorView,
      pos: number,
      showInlineAlert?: boolean
    ) => {
      if (!onImageUpload) {
        return;
      }

      const fileType = file.type;
      const isImage = fileType.startsWith(FileType.IMAGE);

      if (isImage && !allowImageUpload) {
        return;
      }

      if (!isImage && !allowFileUpload) {
        showInlineAlert
          ? setErrorMessage(t('message.only-image-files-supported'))
          : showErrorToast(t('message.only-image-files-supported'));

        return;
      }

      try {
        // Get the current state
        const { state } = view;
        const { tr } = state;

        // Create the temporary node
        const tempNode = state.schema.nodes.fileAttachment.create({
          url: '',
          fileName: file.name,
          fileSize: file.size,
          mimeType: file.type,
          isUploading: true,
          uploadProgress: 0,
          tempFile: file,
          isImage,
          alt: file.name,
        });

        // Create and dispatch the transaction for the temporary node
        const tempTr = tr.insert(pos, tempNode);
        view.dispatch(tempTr);

        // Start the upload using the existing onImageUpload function
        const url = await onImageUpload(file, entityType, entityFqn);

        // Get the current state after upload
        const currentState = view.state;
        const currentTr = currentState.tr;

        // Find the position of the temporary node
        const tempNodePos = findTempNodePosition(view, file);

        // If we can't find the temporary node, it might have been removed
        // In this case, we'll insert the final node at the original position
        if (tempNodePos === -1) {
          const finalNode = currentState.schema.nodes.fileAttachment.create({
            url,
            fileName: file.name,
            fileSize: file.size,
            mimeType: file.type,
            isUploading: false,
            uploadProgress: 100,
            isImage,
            alt: file.name,
          });

          currentTr.insert(pos, finalNode);
          view.dispatch(currentTr);

          return;
        }

        // Create the final node
        const finalNode = currentState.schema.nodes.fileAttachment.create({
          url,
          fileName: file.name,
          fileSize: file.size,
          mimeType: file.type,
          isUploading: false,
          uploadProgress: 100,
          isImage,
          alt: file.name,
        });

        // Replace the temporary node with the final node at the correct position
        currentTr.replaceWith(tempNodePos, tempNodePos + 1, finalNode);
        view.dispatch(currentTr.setMeta(ENDS_UPLOAD, true));
      } catch (error) {
        handleUploadError(view, file, error, showInlineAlert);
      }
    },
    [
      onImageUpload,
      allowImageUpload,
      allowFileUpload,
      entityType,
      entityFqn,
      t,
      handleUploadError,
    ]
  );

  const value: EntityAttachmentType = useMemo(
    () => ({
      entityType,
      entityFqn,
      handleFileUpload,
      errorMessage,
      handleErrorMessage,
      allowImageUpload,
      allowFileUpload,
      isPopoverOpenRef,
      setPopoverOpen,
    }),
    [
      entityType,
      entityFqn,
      handleFileUpload,
      errorMessage,
      handleErrorMessage,
      allowImageUpload,
      allowFileUpload,
      setPopoverOpen,
    ]
  );

  return (
    <EntityAttachmentContext.Provider value={value}>
      {children}
    </EntityAttachmentContext.Provider>
  );
};
