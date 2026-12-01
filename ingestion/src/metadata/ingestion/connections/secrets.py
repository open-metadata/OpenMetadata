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

"""
Connection secrets utils
"""

from functools import wraps
from typing import Any, TypeVar, cast

from pydantic import BaseModel

from metadata.ingestion.models.custom_pydantic import CustomSecretStr

S = TypeVar("S")


def copy_connection_settings(settings: S, memo: dict[int, object] | None = None) -> S:
    """Detach settings graphs without cloning live sessions, clients or auth objects.

    Only Pydantic storage and ordinary built-in containers are owned configuration.
    Bypassing model copy hooks also keeps opaque values out of ``deepcopy``.
    """
    memo = {} if memo is None else memo
    identity = id(settings)
    if identity in memo:
        return cast("S", memo[identity])
    if isinstance(settings, BaseModel):
        copied: Any = object.__new__(type(settings))
        memo[identity] = copied
        for storage in ("__dict__", "__pydantic_extra__", "__pydantic_private__", "__pydantic_fields_set__"):
            if hasattr(settings, storage):
                object.__setattr__(copied, storage, copy_connection_settings(getattr(settings, storage), memo))
        return cast("S", copied)
    if type(settings) is dict:
        copied = {}
        memo[identity] = copied
        for key, value in settings.items():
            copied[copy_connection_settings(key, memo)] = copy_connection_settings(value, memo)
        return cast("S", copied)
    if type(settings) is list:
        copied = []
        memo[identity] = copied
        copied.extend(copy_connection_settings(value, memo) for value in settings)
        return cast("S", copied)
    if type(settings) is set:
        copied = set()
        memo[identity] = copied
        copied.update(copy_connection_settings(value, memo) for value in settings)
        return cast("S", copied)
    if type(settings) in (tuple, frozenset):
        container_type = cast("type[tuple] | type[frozenset]", type(settings))
        values = [copy_connection_settings(value, memo) for value in cast("tuple | frozenset", settings)]
        # A tuple can recur through a mutable container while its items are copied.
        if identity in memo:
            return cast("S", memo[identity])
        copied = container_type(values)
        memo[identity] = copied
        return cast("S", copied)
    return settings


# Annotated CustomSecretStr does not like the get_secret_value()
# pylint: disable=no-member
def update_connection_opts_args(connection):
    if hasattr(connection, "connectionOptions") and connection.connectionOptions and connection.connectionOptions.root:
        for key, value in connection.connectionOptions.root.items():
            if isinstance(value, str):
                connection.connectionOptions.root[key] = CustomSecretStr(value).get_secret_value()
    if (
        hasattr(connection, "connectionArguments")
        and connection.connectionArguments
        and connection.connectionArguments.root
    ):
        for key, value in connection.connectionArguments.root.items():
            if isinstance(value, str):
                connection.connectionArguments.root[key] = CustomSecretStr(value).get_secret_value()


def resolve_connection_values(connection: S) -> S:
    """Resolve driver option secrets into a detached working configuration."""
    connection = copy_connection_settings(connection)
    update_connection_opts_args(connection)
    return connection


def connection_with_options_secrets(fn):
    """Decorator used for get any secret from the Secrets Manager that has been passed inside connection options
    or arguments.
    """

    @wraps(fn)
    def inner(connection, *args, **kwargs):
        connection = resolve_connection_values(connection)
        return fn(connection, *args, **kwargs)

    return inner
