/*
 *  Copyright 2025 Collate.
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
package org.openmetadata.service.security.saml;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.onelogin.saml2.Auth;
import com.onelogin.saml2.authn.AuthnRequestParams;
import com.onelogin.saml2.authn.SamlResponse;
import com.onelogin.saml2.factory.SamlMessageFactory;
import com.onelogin.saml2.http.HttpRequest;
import com.onelogin.saml2.settings.Saml2Settings;
import com.onelogin.saml2.util.Constants;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import javax.xml.xpath.XPathExpressionException;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.felix.http.javaxwrappers.HttpServletRequestWrapper;
import org.apache.felix.http.javaxwrappers.HttpServletResponseWrapper;
import org.openmetadata.catalog.security.client.SamlSSOClientConfig;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.system.TestLoginProtocol;
import org.openmetadata.schema.system.TestLoginResult;
import org.openmetadata.schema.system.TestLoginStage;
import org.openmetadata.service.exception.AuthenticationException;
import org.openmetadata.service.security.auth.TestLoginService;
import org.openmetadata.service.security.auth.TestLoginStageRecorder;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The SAML leg of a Test Login. It sends the admin to the CANDIDATE identity provider and, when the
 * provider posts back to the ACS, validates the assertion against the candidate's certificate and
 * settings exactly as {@link org.openmetadata.service.security.auth.SamlAuthServletHandler} does for
 * a real login — using settings built by the same {@link SamlSettingsHolder#buildSettings}, and never
 * installing them over the live ones. It stops before any user is provisioned or token issued.
 */
@Slf4j
public final class TestLoginSamlHandler {
  private static final String SAML_RESPONSE_PARAMETER = "SAMLResponse";

  public record Authorization(String authorizationUrl, String requestId) {}

  private TestLoginSamlHandler() {}

  /**
   * The SP-initiated sign-in URL at the candidate provider, carrying the Test Login marker as
   * RelayState. With a RelayState supplied and {@code stay=true}, OneLogin neither reads a request
   * nor writes a response — it only builds, and when configured signs, the redirect URL.
   */
  @SneakyThrows
  public static Authorization authorize(SamlSSOClientConfig candidate, String marker) {
    Auth auth = new Auth(SamlSettingsHolder.buildSettings(candidate), null, null);
    String url = auth.login(marker, new AuthnRequestParams(false, false, true), true);
    return new Authorization(url, auth.getLastRequestId());
  }

  /** Validates the posted response against the candidate and resolves the identity it carries. */
  public static TestLoginResult complete(
      SecurityConfiguration candidate,
      String requestId,
      HttpServletRequest request,
      HttpServletResponse response) {
    TestLoginStageRecorder recorder = TestLoginStageRecorder.forProtocol(TestLoginProtocol.SAML);
    recorder.pass(TestLoginStage.STARTED);
    recorder.pass(TestLoginStage.REDIRECTED);
    Optional<Auth> validated =
        hasSamlResponse(request, recorder)
            ? validate(candidate, requestId, request, response, recorder)
            : Optional.empty();
    return validated
        .map(
            auth ->
                TestLoginService.resolveSamlIdentity(
                    candidate,
                    assertionOf(auth),
                    SamlSettingsHolder.domainFor(candidate.getAuthorizerConfiguration()),
                    teamsOf(auth, candidate),
                    recorder))
        .orElseGet(() -> TestLoginService.failure(TestLoginProtocol.SAML, recorder));
  }

  private static boolean hasSamlResponse(
      HttpServletRequest request, TestLoginStageRecorder recorder) {
    boolean present = !nullOrEmpty(request.getParameter(SAML_RESPONSE_PARAMETER));
    if (present) {
      recorder.pass(TestLoginStage.TOKEN_RECEIVED);
    } else {
      recorder.fail(TestLoginStage.TOKEN_RECEIVED, "The identity provider posted no SAMLResponse.");
    }
    return present;
  }

  private static Optional<Auth> validate(
      SecurityConfiguration candidate,
      String requestId,
      HttpServletRequest request,
      HttpServletResponse response,
      TestLoginStageRecorder recorder) {
    Optional<Auth> validated = Optional.empty();
    try {
      Saml2Settings settings =
          SamlSettingsHolder.buildSettings(
              candidate.getAuthenticationConfiguration().getSamlConfiguration());
      HttpServletRequestWrapper wrappedRequest = new HttpServletRequestWrapper(request);
      Auth auth = new Auth(settings, wrappedRequest, new HttpServletResponseWrapper(response));
      ValidatedResponse validatedResponse = new ValidatedResponse();
      auth.setSamlMessageFactory(validatedResponse);
      auth.processResponse(requestId);
      if (SamlResponseValidator.isAccepted(auth)) {
        if (requestId == null || !validatedResponse.response.answers(requestId)) {
          throw new AuthenticationException(
              "SAML response does not answer this test login's request");
        }
        SamlResponseValidator.validate(settings, wrappedRequest);
        validated = Optional.of(auth);
        recorder.pass(TestLoginStage.TOKEN_VALIDATED);
      } else {
        recorder.fail(
            TestLoginStage.TOKEN_VALIDATED,
            "The SAML response was not accepted: " + SamlResponseValidator.rejectionReason(auth));
      }
    } catch (Exception e) {
      // processResponse declares Exception; settings, signature and XML failures all arrive here.
      LOG.debug("Test login could not validate the SAML response", e);
      recorder.fail(
          TestLoginStage.TOKEN_VALIDATED,
          "The SAML response was not accepted: " + TestLoginService.rootMessage(e));
    }
    return validated;
  }

  private static final class ValidatedResponse implements SamlMessageFactory {
    private VerifiedAssertion response;

    @Override
    public SamlResponse createSamlResponse(Saml2Settings settings, HttpRequest request)
        throws Exception {
      response =
          SamlResponseValidator.atConfiguredAcs(new VerifiedAssertion(settings, request), settings);
      return response;
    }
  }

  private static final class VerifiedAssertion extends SamlResponse {
    private VerifiedAssertion(Saml2Settings settings, HttpRequest request) throws Exception {
      super(settings, request);
    }

    private boolean answers(String requestId) throws XPathExpressionException {
      NodeList confirmations =
          queryAssertion(
              "/saml:Subject/saml:SubjectConfirmation[@Method='"
                  + Constants.CM_BEARER
                  + "']/saml:SubjectConfirmationData");
      for (int i = 0; i < confirmations.getLength(); i++) {
        if (confirmations.item(i) instanceof Element confirmation
            && requestId.equals(confirmation.getAttribute("InResponseTo"))) {
          return true;
        }
      }
      return false;
    }
  }

  private static TestLoginService.SamlAssertionAccessor assertionOf(Auth auth) {
    return new TestLoginService.SamlAssertionAccessor() {
      @Override
      public Collection<String> getAttribute(String attributeName) {
        return auth.getAttribute(attributeName);
      }

      @Override
      public String getNameId() {
        return auth.getNameId();
      }
    };
  }

  /** Mirrors the live handler: the attribute named by jwtTeamClaimMapping carries the teams. */
  private static List<String> teamsOf(Auth auth, SecurityConfiguration candidate) {
    String teamClaimMapping = candidate.getAuthenticationConfiguration().getJwtTeamClaimMapping();
    Collection<String> teams =
        nullOrEmpty(teamClaimMapping) ? null : auth.getAttribute(teamClaimMapping);
    return teams == null ? List.of() : List.copyOf(teams);
  }
}
