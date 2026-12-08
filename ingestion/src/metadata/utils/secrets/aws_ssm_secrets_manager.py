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
Secrets manager implementation using AWS SSM Parameter Store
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


class AWSSSMSecretsManager(AWSBasedSecretsManager):
    """
    AWS SSM Parameter Store Secret Manager Class
    """

    def __init__(self, loader: SecretsManagerClientLoader):
        super().__init__(client="ssm", provider=SecretsManagerProvider.aws, loader=loader)

    def get_string_value(self, secret_id: str) -> str | None:
        """
        :param secret_id: The parameter name to retrieve.
        :return: The value of the parameter. When the parameter is not present, it throws a `ValueError` exception.
        """
        if secret_id is None:
            raise ValueError("[name] argument is None")

        try:
            kwargs = {"Name": secret_id, "WithDecryption": True}
            response = self.client.get_parameter(**kwargs)
            logger.debug("Got value for parameter %s.", loggable_reference(secret_id))
        except ClientError as err:
            logger.debug(scrub_for_reference(traceback.format_exc(), secret_id))
            logger.error(
                f"Couldn't get value for parameter [{loggable_reference(secret_id)}]: {describe_error(err, secret_id)}"
            )
            raise err  # noqa: TRY201
        if "Parameter" in response and "Value" in response["Parameter"]:
            return response["Parameter"]["Value"] if response["Parameter"]["Value"] != NULL_VALUE else None
        raise ValueError(f"Parameter for parameter name [{loggable_reference(secret_id)}] not present in the response.")
