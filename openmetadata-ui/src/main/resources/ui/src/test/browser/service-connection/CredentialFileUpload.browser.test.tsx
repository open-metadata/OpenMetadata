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
/**
 * Snowflake's key-pair private key, a `fileOrInput` credential field, from
 * playwright/e2e/Flow/CredentialFileUpload.spec.ts: a file chosen with the
 * picker or dropped on the zone replaces the drop zone and paste box with its
 * chip, removing the chip brings both back empty, and a file that is not
 * UTF-8 text is refused with nothing attached.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { suiteTimeout } from '../timeouts';
import {
  openAddDatabaseService,
  serveNoServiceNamed,
} from './serviceConnection';

const PEM_CONTENT =
  '-----BEGIN PRIVATE KEY-----\nMIIEvgIBADANBgkq\n-----END PRIVATE KEY-----\n';
const PEM_TYPE = 'application/x-pem-file';

const privateKey = () => page.getByCSS('[data-field-name="privateKey"]');
const dropZone = () => privateKey().getByTestId('credential-file-dropzone');
const pasteBox = () => privateKey().getByRole('textbox');
const fileName = () => privateKey().getByTestId('credential-file-name');

/** The private key sits behind the key-pair auth method, so pick that first. */
const openPrivateKeyField = async () => {
  serveNoServiceNamed();
  await openAddDatabaseService('Snowflake');
  await userEvent.click(page.getByTestId('auth-method-1'));

  await expect.element(dropZone()).toBeVisible();
  await expect.element(pasteBox()).toBeVisible();
};

const chooseFile = (file: File) =>
  userEvent.upload(privateKey().getByTestId('credential-file-input'), file);

/** No user-event helper drops a file, so the drop event is built here. */
const dropFile = (file: File) => {
  const dataTransfer = new DataTransfer();
  dataTransfer.items.add(file);
  dropZone()
    .element()
    .dispatchEvent(
      new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer })
    );
};

describe('Credential file upload', suiteTimeout(150_000), () => {
  test('a key chosen with the file picker replaces the drop zone and paste box with its chip', async () => {
    await openPrivateKeyField();
    await chooseFile(
      new File([PEM_CONTENT], 'snowflake_key.pem', { type: PEM_TYPE })
    );

    await expect.element(fileName()).toHaveTextContent('snowflake_key.pem');
    await expect.element(dropZone()).not.toBeInTheDocument();
    await expect.element(pasteBox()).not.toBeInTheDocument();
  });

  test('a key dropped on the zone is attached, and removing it restores an empty field', async () => {
    await openPrivateKeyField();
    dropFile(new File([PEM_CONTENT], 'dropped_key.pem', { type: PEM_TYPE }));

    await expect.element(fileName()).toHaveTextContent('dropped_key.pem');

    await userEvent.click(privateKey().getByTestId('credential-file-remove'));

    await expect.element(dropZone()).toBeVisible();
    await expect.element(pasteBox()).toHaveValue('');
    expect(fileName().elements()).toHaveLength(0);
  });

  test('a file that is not UTF-8 text is refused and nothing is attached', async () => {
    await openPrivateKeyField();
    // Bytes that cannot decode as UTF-8: a DER/PKCS#12 payload in miniature.
    await chooseFile(
      new File(
        [new Uint8Array([0x30, 0x82, 0xff, 0xfe, 0xff])],
        'keystore.pem',
        {
          type: PEM_TYPE,
        }
      )
    );

    await expect
      .element(privateKey().getByRole('alert'))
      .toHaveTextContent('This file is not UTF-8 text.');
    await expect.element(dropZone()).toBeVisible();
    await expect.element(pasteBox()).toHaveValue('');
    expect(
      privateKey().getByTestId('credential-file-chip').elements()
    ).toHaveLength(0);
  });
});
