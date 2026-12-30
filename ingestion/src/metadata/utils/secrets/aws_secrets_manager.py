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
Secrets manager implementation using AWS Secrets Manager
"""

import traceback

from botocore.exceptions import ClientError

from metadata.generated.schema.security.secrets.secretsManagerClientLoader import (
    SecretsManagerClientLoader,
)
from metadata.generated.schema.security.secrets.secretsManagerProvider import (
    SecretsManagerProvider,
)
from metadata.utils.secrets.aws_based_secrets_manager import (
    NULL_VALUE,
    AWSBasedSecretsManager,
)
from metadata.utils.secrets.secrets_manager import describe_error, loggable_reference, logger, scrub_for_reference


class AWSSecretsManager(AWSBasedSecretsManager):
    """
    Secrets Manager Implementation Class
    """

    def __init__(self, loader: SecretsManagerClientLoader):
        super().__init__(client="secretsmanager", provider=SecretsManagerProvider.aws, loader=loader)

    def get_string_value(self, secret_id: str) -> str | None:
        """
        :param secret_id: The secret id to retrieve. Current stage is always retrieved.
        :return: The value of the secret. When the secret is a string, the value is
                 contained in the `SecretString` field. When the secret is bytes or not present,
                 it throws a `ValueError` exception.
        """
        if secret_id is None:
            raise ValueError("[name] argument is None")

        try:
            kwargs = {"SecretId": secret_id}
            response = self.client.get_secret_value(**kwargs)
            logger.debug("Got value for secret %s.", loggable_reference(secret_id))
        except ClientError as err:
            logger.debug(scrub_for_reference(traceback.format_exc(), secret_id))
            logger.error(
                f"Couldn't get value for secret [{loggable_reference(secret_id)}]: {describe_error(err, secret_id)}"
            )
            raise err  # noqa: TRY201
        if "SecretString" in response:
            return response["SecretString"] if response["SecretString"] != NULL_VALUE else None
        raise ValueError(f"SecretString for secret [{loggable_reference(secret_id)}] not present in the response.")
