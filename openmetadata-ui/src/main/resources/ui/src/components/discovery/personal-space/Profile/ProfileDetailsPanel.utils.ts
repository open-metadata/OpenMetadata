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

import { AuthProvider } from '../../../../generated/settings/settings';
import type {
  ProfileSecurityRowContribution,
  ProfileSecurityRowProps,
} from '../../../../utils/ExtensionPointTypes';

/**
 * Auth providers whose password OpenMetadata can change. LDAP keeps the
 * credential in the directory: its authenticator rejects a change (501).
 */
const PASSWORD_OWNING_PROVIDERS: ReadonlySet<AuthProvider> = new Set([
  AuthProvider.Basic,
]);

/**
 * The SECURITY section is offered on a live profile that is your own, or to an
 * admin acting on someone else, on a password-owning provider. With an external
 * IdP (SAML, OIDC, Google, LDAP, ...) the credential lives there, and a bot
 * authenticates with a JWT, so the section is hidden rather than offered as an
 * action that would always fail.
 */
export const canUserChangePassword = ({
  provider,
  isSelf,
  isAdmin,
  isDeleted,
  isBot,
}: {
  provider?: AuthProvider;
  isSelf: boolean;
  isAdmin?: boolean;
  isDeleted?: boolean;
  isBot?: boolean;
}): boolean => {
  if (isDeleted || isBot) {
    return false;
  }

  return (
    Boolean(provider && PASSWORD_OWNING_PROVIDERS.has(provider)) &&
    (isSelf || Boolean(isAdmin))
  );
};

/** The contributed SECURITY rows that apply to this profile; a row without a condition always does. */
export const getApplicableSecurityRows = (
  contributions: ProfileSecurityRowContribution[],
  props: ProfileSecurityRowProps
): ProfileSecurityRowContribution[] =>
  contributions.filter(
    (contribution) => contribution.condition?.(props) ?? true
  );
