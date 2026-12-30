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
Expand sqlalchemy types to map them to OpenMetadata DataType
"""

# pylint: disable=duplicate-code,abstract-method
import traceback
from uuid import UUID

from sqlalchemy.sql.sqltypes import String, TypeDecorator

from metadata.utils.logger import profiler_logger

logger = profiler_logger()


class UUIDString(TypeDecorator):
    """
    Store a UUID as a string, validating that the value is a well-formed UUID.
    """

    impl = String
    cache_ok = True

    @property
    def python_type(self):
        return str

    @staticmethod
    def validate(value: str) -> UUID:
        """
        Make sure the data is of correct type
        """
        try:
            return UUID(value)
        except ValueError as err:
            logger.debug(traceback.format_exc())
            logger.error(f"Error converting value [{value}] to UUID: {err}")
            raise err  # noqa: TRY201

    def process_result_value(self, value: str | UUID, dialect):
        """This is executed during result retrieval

        Args:
            value: database record
            dialect: database dialect
        Returns:
            Original UUID or string value
        """
        return value

    def process_literal_param(self, value, dialect):
        if isinstance(value, UUID):
            return str(value)
        self.validate(value)
        return value
