/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.secrets.converter;

import java.util.List;
import java.util.Map;
import org.openmetadata.schema.security.credentials.GCPCredentials;
import org.openmetadata.schema.security.credentials.GCPCredentialsPath;
import org.openmetadata.schema.security.credentials.GCPExternalAccount;
import org.openmetadata.schema.security.credentials.GCPValues;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Converter class to get an {@link GCPCredentials} object.
 *
 * <p>The {@code gcpConfig} property is a JSON-Schema {@code oneOf} of four branches -- {@link
 * GCPValues} ({@code service_account}), {@link GCPCredentialsPath} ({@code gcp_credential_path}),
 * {@link GCPExternalAccount} ({@code external_account}) and the inline {@code gcp_adc}. The {@code
 * gcp_adc} branch has no generated POJO (its inline definition declares no {@code javaType}, and
 * extracting it would break the ingestion container's import of {@code GcpADC} from {@code
 * gcpCredentials.py}), and its {@code type}/{@code projectId} fields are a subset of {@link
 * GCPValues}'s. Re-typing such a payload would therefore bind it into {@code GCPValues} -- violating
 * the {@code gcpValues.json} {@code const: "service_account"} and injecting four synthetic
 * Google-endpoint defaults ({@code authUri}, {@code tokenUri}, {@code authProviderX509CertUrl},
 * {@code universeDomain}). A {@code gcp_adc} payload is therefore left as the {@link
 * java.util.LinkedHashMap} Jackson produced -- exactly what the user submitted, with no branch
 * rewrite and no injected defaults; the branch declares no {@code format: password} leaf, so nothing
 * escapes masking.
 */
public class GcpCredentialsClassConverter extends ClassConverter {

  private static final String GCP_CONFIG = "gcpConfig";
  private static final String GCP_ADC_TYPE = "gcp_adc";
  private static final List<Class<?>> CONNECTION_CLASSES =
      List.of(GCPValues.class, GCPCredentialsPath.class, GCPExternalAccount.class);

  public GcpCredentialsClassConverter() {
    super(GCPCredentials.class);
  }

  @Override
  public Object convert(Object object) {
    GCPCredentials gcpCredentials = (GCPCredentials) JsonUtils.convertValue(object, this.clazz);

    final Object gcpConfig = gcpCredentials.getGcpConfig();
    if (gcpConfig != null && !isGcpAdc(gcpConfig)) {
      tryToConvert(GCP_CONFIG, gcpConfig, CONNECTION_CLASSES)
          .ifPresent(gcpCredentials::setGcpConfig);
    }

    return gcpCredentials;
  }

  /**
   * Returns {@code true} when {@code gcpConfig} is the inline {@code gcp_adc} branch, which has no
   * generated POJO and must be left as the {@link java.util.LinkedHashMap} Jackson produced. See
   * the class-level Javadoc.
   */
  private static boolean isGcpAdc(final Object gcpConfig) {
    return gcpConfig instanceof Map<?, ?> map && GCP_ADC_TYPE.equals(map.get("type"));
  }
}
