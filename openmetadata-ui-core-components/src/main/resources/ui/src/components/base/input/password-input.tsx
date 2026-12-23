import { Button } from '@/components/base/buttons/button';
import { HintText } from '@/components/base/input/hint-text';
import { Label } from '@/components/base/input/label';
import { TextAreaBase } from '@/components/base/textarea/textarea';
import { cx } from '@/utils/cx';
import { Eye, EyeOff, UploadCloud01 } from '../../../icons';
import { forwardRef, useId, useState } from 'react';
import { FileTrigger } from 'react-aria-components';
import { InputBase, TextField, type InputBaseProps } from './input';

interface BaseProps {
  label?: string;
  hint?: React.ReactNode;
  hideRequiredIndicator?: boolean;
  /** When true, shows an upload link-button in the label trailing area. */
  allowUpload?: boolean;
  /** Accepted file extensions forwarded to the file picker (e.g. ['.pem', '.key']). */
  acceptedFileTypes?: string[];
  /** Label for the upload button. Defaults to "Upload key file". */
  uploadLabel?: string;
  /** When true, renders a multiline TextAreaBase instead of single-line InputBase. */
  multiline?: boolean;
  /** Number of visible rows for the textarea (only used when multiline=true). */
  rows?: number;
}

export interface PasswordInputProps
  extends Omit<InputBaseProps, 'label' | 'hint' | 'trailingSlot'>,
    BaseProps {}

export const PasswordInput = forwardRef<
  HTMLInputElement,
  Omit<PasswordInputProps, 'ref'>
>(function PasswordInput(
  {
    size = 'sm',
    fontSize = 'sm',
    placeholder,
    label,
    hint,
    hideRequiredIndicator,
    allowUpload = false,
    acceptedFileTypes,
    uploadLabel = 'Upload key file',
    multiline = false,
    rows,
    groupRef,
    iconClassName,
    inputClassName,
    wrapperClassName,
    tooltipClassName,
    inputDataTestId,
    // Everything else (value, onChange, isRequired, isDisabled, isInvalid, id, etc.)
    // goes into ...props so they reach TextField/AriaTextField
    ...props
  },
  ref
) {
  const [showPassword, setShowPassword] = useState(false);
  const { onChange, isRequired, isDisabled, isInvalid, value } = props;

  const labelId = useId();

  const handleFileSelect = (files: FileList | null) => {
    if (files?.[0] && onChange) {
      files[0].text().then((content) => onChange(content));
    }
  };

  const revealButton = (
    <button
      className={cx(
        'tw:flex tw:cursor-pointer tw:items-center tw:text-fg-quaternary tw:transition-colors tw:duration-200 tw:hover:text-fg-quaternary_hover tw:border-0 tw:bg-transparent tw:p-0',
        multiline ? 'tw:absolute tw:right-2 tw:top-2' : 'tw:absolute tw:right-3'
      )}
      tabIndex={-1}
      type="button"
      onClick={() => setShowPassword((v) => !v)}>
      {showPassword ? <EyeOff size={20} /> : <Eye size={20} />}
    </button>
  );

  // labelRow is rendered OUTSIDE TextField so FileTrigger's hidden <input type="file">
  // never enters AriaTextField's InputContext and doesn't receive the controlled value.
  const labelRow =
    label || allowUpload ? (
      <div className="tw:flex tw:w-full tw:items-center tw:justify-between tw:gap-2">
        {label && (
          <Label
            id={labelId}
            isRequired={
              hideRequiredIndicator ? !hideRequiredIndicator : isRequired
            }>
            {label}
          </Label>
        )}
        {allowUpload && (
          <FileTrigger
            acceptedFileTypes={acceptedFileTypes}
            onSelect={handleFileSelect}>
            <Button
              color="link-color"
              iconLeading={UploadCloud01}
              isDisabled={isDisabled}
              size="xs"
              type="button">
              {uploadLabel}
            </Button>
          </FileTrigger>
        )}
      </div>
    ) : null;

  return (
    <div className="tw:flex tw:h-max tw:w-full tw:flex-col tw:items-start tw:justify-start tw:gap-1.5">
      {labelRow}
      <TextField
        {...props}
        aria-label={
          props['aria-label'] ??
          (label || props['aria-labelledby'] ? undefined : placeholder)
        }
        aria-labelledby={
          props['aria-labelledby'] ??
          (label && !props['aria-label'] ? labelId : undefined)
        }
        value={value ?? ''}>
        {multiline ? (
          <div className="tw:relative tw:w-full">
            <TextAreaBase
              className={cx(
                'tw:pr-8',
                !showPassword && 'tw:[-webkit-text-security:disc]',
                inputClassName
              )}
              placeholder={placeholder}
              rows={rows}
            />
            {revealButton}
          </div>
        ) : (
          <InputBase
            fontSize={fontSize}
            groupRef={groupRef}
            iconClassName={iconClassName}
            inputClassName={cx('tw:pr-9', inputClassName)}
            inputDataTestId={inputDataTestId}
            isDisabled={isDisabled}
            isInvalid={isInvalid}
            isRequired={isRequired}
            placeholder={placeholder}
            ref={ref}
            size={size}
            tooltipClassName={tooltipClassName}
            trailingSlot={revealButton}
            type={showPassword ? 'text' : 'password'}
            wrapperClassName={wrapperClassName}
          />
        )}
      </TextField>
      {hint && <HintText isInvalid={isInvalid}>{hint}</HintText>}
    </div>
  );
});

PasswordInput.displayName = 'PasswordInput';
