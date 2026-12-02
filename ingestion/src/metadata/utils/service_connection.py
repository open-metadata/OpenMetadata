#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""Detect server-masked credentials without resolving external secrets."""

from typing import Any

# PasswordEntityMasker.PASSWORD_MASK. The API substitutes this for every secret field
# when the caller is not a bot (Authorizer.shouldMaskPasswords == !subjectContext.isBot()).
SERVER_PASSWORD_MASK = "*" * 9


def find_masked_fields(value: Any, path: str = "") -> list[str]:
    """Collect dotted paths of connection fields holding the server's password mask.

    Walks the dumped connection rather than the model so that `secret:` references are
    left untouched: resolving one would mean a live call to the secrets manager, which
    a validation pass has no business making.
    """
    if isinstance(value, str):
        return [path] if value == SERVER_PASSWORD_MASK else []
    if isinstance(value, dict):
        return [
            masked
            for key, child in value.items()
            for masked in find_masked_fields(child, f"{path}.{key}" if path else str(key))
        ]
    if isinstance(value, list):
        return [masked for index, child in enumerate(value) for masked in find_masked_fields(child, f"{path}[{index}]")]
    return []
