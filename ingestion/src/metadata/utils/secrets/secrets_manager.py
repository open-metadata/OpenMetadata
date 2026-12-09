#  Copyright 2022 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""
Secrets manager interface
"""

import re
from abc import abstractmethod

from metadata.utils.logger import ingestion_logger
from metadata.utils.singleton import Singleton

logger = ingestion_logger()

HIDDEN_REFERENCE = "[hidden]"
# The server names a secret `/<prefix>/<cluster>/...` and cleans the parts to `[A-Za-z0-9/_-]`; the
# prefix and cluster name may also hold a `.`. Whatever else follows `secret:` may be the credential
# itself, typed into the field, so only that shape is shown. A real id that fails it (an empty part,
# over 512 characters) is hidden too: that costs a clue in the log, never a secret.
_SERVER_REFERENCE = re.compile(r"(/[A-Za-z0-9_.-]+){3,}")
_MAX_REFERENCE_LENGTH = 512


def loggable_reference(secret_id: str | None) -> str:
    """The secret id as it may appear in a log line or an error message."""
    shown = HIDDEN_REFERENCE
    if secret_id is not None and len(secret_id) <= _MAX_REFERENCE_LENGTH and _SERVER_REFERENCE.fullmatch(secret_id):
        shown = secret_id
    return shown


def is_reference_hidden(secret_id: str | None) -> bool:
    return loggable_reference(secret_id) == HIDDEN_REFERENCE


def describe_error(exc: BaseException, secret_id: str | None) -> str:
    """The error as a log line or a message may show it. For a hidden id only what cannot hold the
    id is kept: the error's type, and any HTTP status or AWS error code on it or on its cause."""
    if not is_reference_hidden(secret_id):
        return str(exc)
    kinds = [type(exc).__name__]
    for error in (exc, exc.__cause__ or exc.__context__):
        status = getattr(error, "status", None)
        response = getattr(error, "response", None)
        code = response.get("Error", {}).get("Code") if isinstance(response, dict) else None
        kinds += [str(status)] if isinstance(status, int) else []
        kinds += [code] if isinstance(code, str) else []
    return f"{HIDDEN_REFERENCE} ({', '.join(dict.fromkeys(kinds))})"


def scrub_for_reference(text: str, secret_id: str | None) -> str:
    """`text` when the secret id may be shown, else a placeholder. A provider's error or a traceback
    can repeat a hidden id in forms no replace would catch, such as percent-encoded in a URL."""
    return HIDDEN_REFERENCE if is_reference_hidden(secret_id) else text


class SecretsManager(metaclass=Singleton):
    """
    Abstract class implemented by different secrets' manager providers.

    It contains a set of auxiliary methods for adding missing fields which have been encrypted in the secrets' manager
    providers.
    """

    @abstractmethod
    def get_string_value(self, secret_id: str) -> str:
        """
        :param secret_id: The secret id to retrieve
        :return: The value of the secret
        """
