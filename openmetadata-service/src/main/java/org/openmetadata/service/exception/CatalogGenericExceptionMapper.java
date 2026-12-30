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

package org.openmetadata.service.exception;

import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON_TYPE;
import static jakarta.ws.rs.core.Response.Status.BAD_REQUEST;
import static jakarta.ws.rs.core.Response.Status.CONFLICT;
import static jakarta.ws.rs.core.Response.Status.FORBIDDEN;
import static jakarta.ws.rs.core.Response.Status.Family;
import static jakarta.ws.rs.core.Response.Status.NOT_FOUND;
import static jakarta.ws.rs.core.Response.Status.UNAUTHORIZED;

import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.json.JsonException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.ExceptionMapper;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.concurrent.ThreadLocalRandom;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.openmetadata.sdk.exception.WebServiceException;
import org.openmetadata.service.llm.LLMCompletionException;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.resources.rdf.AgentSparqlTransport;
import org.openmetadata.service.rules.RuleValidationException;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.AuthorizationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Slf4j
public class CatalogGenericExceptionMapper implements ExceptionMapper<Throwable> {
  private static final String NO_MODEL_ANSWER =
      "The AI model gave no usable answer. Try again later.";

  @Context private UriInfo uriInfo;

  @Override
  public Response toResponse(Throwable ex) {
    LOG.debug(ex.getMessage());
    // Accepted layering exception: the shared mapper routes the agent path through the
    // endpoint's transport so filter-stage failures keep the stable envelope. If a second
    // endpoint ever needs this, introduce a mapper extension point instead of a second branch.
    if (AgentSparqlTransport.isAgentSparqlRequest(uriInfo)) {
      return AgentSparqlTransport.errorResponse(ex);
    }
    if (ex instanceof RdfPolicyFilterUnavailableException missingFilter) {
      return getResponse(Response.Status.SERVICE_UNAVAILABLE, missingFilter.getMessage());
    }
    if (ex instanceof OntologyValidationException validation) {
      return Response.status(BAD_REQUEST)
          .type(APPLICATION_JSON_TYPE)
          .entity(validation.getError())
          .build();
    } else if (ex instanceof RuleValidationException) {
      return getRuleViolationResponse(ex);
    } else if (ex instanceof BadRequestException || ex instanceof IllegalArgumentException) {
      return getResponse(BAD_REQUEST, ex.getMessage());
    } else if (ex instanceof JsonException) {
      return getResponse(BAD_REQUEST, ex.getMessage());
    } else if (ex instanceof ProcessingException) {
      return getResponse(BAD_REQUEST, "Invalid request parameter");
    } else if (ex instanceof UnableToExecuteStatementException) {
      Throwable cause = ex.getCause();
      if (isDuplicateKeyException(cause)) {
        return getResponse(CONFLICT, CatalogExceptionMessage.ENTITY_ALREADY_EXISTS);
      }
      if (isIntegrityConstraintViolation(cause)) {
        return getResponse(BAD_REQUEST, "Request violates a database constraint");
      }
    } else if (ex instanceof EntityNotFoundException) {
      return getResponse(NOT_FOUND, ex.getLocalizedMessage());
    } else if (ex instanceof PreconditionFailedException) {
      return getResponse(Response.Status.PRECONDITION_FAILED, ex.getLocalizedMessage());
    } else if (ex instanceof AuthenticationException) {
      return getResponse(UNAUTHORIZED, ex.getLocalizedMessage());
    } else if (ex instanceof AuthorizationException) {
      return getResponse(FORBIDDEN, ex.getLocalizedMessage());
    } else if (ex instanceof LLMCompletionException) {
      // Its message can repeat the provider's answer, which names the account, so only the log has
      // it.
      LOG.warn("The AI model gave no usable answer", ex);
      return getResponse(Response.Status.SERVICE_UNAVAILABLE, NO_MODEL_ANSWER);
    } else if (ex instanceof WebServiceException webServiceException) {
      final Response response = webServiceException.getResponse();
      Family family = response.getStatusInfo().getFamily();
      if (family.equals(Response.Status.Family.REDIRECTION)) {
        return response;
      }
      if (family.equals(Family.SERVER_ERROR)) {
        throwException(ex);
      }

      return getTypedResponse(response, webServiceException);
    } else if (ex instanceof WebApplicationException webApplicationException) {
      final Response response = webApplicationException.getResponse();
      Family family = response.getStatusInfo().getFamily();
      if (family.equals(Response.Status.Family.REDIRECTION)) {
        return response;
      }
      if (family.equals(Family.SERVER_ERROR)) {
        throwException(ex);
      }

      return getResponse(response, ex);
    }

    LOG.info("exception ", ex);
    logUnhandledException(ex);
    return new UnhandledServerException(ex.getMessage()).getResponse();
  }

  public Response getResponse(Response response, Throwable ex) {
    return Response.fromResponse(response)
        .type(APPLICATION_JSON_TYPE)
        .entity(new ErrorMessage(response.getStatus(), ex.getLocalizedMessage()))
        .build();
  }

  /**
   * Keeps the error type a client branches on, such as SETTINGS_MANAGED_BY_ENVIRONMENT.
   * ADR:2026-11-14-typed-client-errors-preserve-their-error-type
   */
  private Response getTypedResponse(Response response, WebServiceException ex) {
    if (ex.getErrorType() == null) {
      return getResponse(response, ex);
    }
    return Response.fromResponse(response)
        .type(APPLICATION_JSON_TYPE)
        .entity(
            new WebServiceException.ErrorMessage(
                response.getStatus(), ex.getErrorType(), ex.getLocalizedMessage()))
        .build();
  }

  public static Response getResponse(Response.Status status, String message) {
    Response.ResponseBuilder builder =
        Response.status(status)
            .type(APPLICATION_JSON_TYPE)
            .entity(new ErrorMessage(status.getStatusCode(), message));
    if (status == UNAUTHORIZED) {
      builder.header("WWW-Authenticate", "om-auth");
    }
    return builder.build();
  }

  private static boolean isDuplicateKeyException(Throwable cause) {
    if (cause instanceof SQLException sqlEx) {
      // MySQL: error code 1062 = ER_DUP_ENTRY; PostgreSQL: SQL state "23505" = unique_violation
      return sqlEx.getErrorCode() == 1062 || "23505".equals(sqlEx.getSQLState());
    }
    return false;
  }

  private static boolean isIntegrityConstraintViolation(Throwable cause) {
    if (cause instanceof SQLException sqlEx) {
      String sqlState = sqlEx.getSQLState();
      // SQLState class 23 = integrity_constraint_violation (FK 23503, NOT NULL 23502, check 23514)
      return cause instanceof SQLIntegrityConstraintViolationException
          || (sqlState != null && sqlState.startsWith("23"));
    }
    return false;
  }

  private Response getRuleViolationResponse(Throwable ex) {
    return Response.status(Response.Status.BAD_REQUEST)
        .type(APPLICATION_JSON_TYPE)
        .entity(
            new WebServiceException.ErrorMessage(
                Response.Status.BAD_REQUEST.getStatusCode(),
                "RULE_VIOLATION",
                ex.getLocalizedMessage()))
        .build();
  }

  private void logUnhandledException(Throwable ex) {
    String errMessage =
        String.format(
            "Got exception: [%s] / message [%s]", ex.getClass().getSimpleName(), ex.getMessage());
    StackTraceElement elem = findFirstResourceCallFromCallStack(ex.getStackTrace());
    String resourceClassName = null;
    if (elem != null) {
      errMessage +=
          String.format(
              " / related resource location: [%s.%s](%s:%d)",
              elem.getClassName(), elem.getMethodName(), elem.getFileName(), elem.getLineNumber());
      resourceClassName = elem.getClassName();
    }

    Logger log = getEffectiveLogger(resourceClassName);
    log.error(errMessage, ex);
  }

  protected void throwException(Throwable exception) {
    final long id = ThreadLocalRandom.current().nextLong();
    throwException(id, exception);
  }

  protected void throwException(long id, Throwable exception) {
    LOG.error(formatLogMessage(id), exception);
  }

  protected String formatLogMessage(long id) {
    return String.format("Error handling a request: %016x", id);
  }

  private StackTraceElement findFirstResourceCallFromCallStack(StackTraceElement[] stackTrace) {
    for (StackTraceElement stackTraceElement : stackTrace) {
      try {
        Class<?> aClass = Class.forName(stackTraceElement.getClassName());
        Path pathAnnotation = aClass.getAnnotation(Path.class);

        if (pathAnnotation != null) {
          return stackTraceElement;
        }
      } catch (ClassNotFoundException e) {
        // skip
      }
    }

    return null;
  }

  private Logger getEffectiveLogger(String resourceClassName) {
    Logger log = LOG;
    if (resourceClassName != null) {
      log = LoggerFactory.getLogger(resourceClassName);
    }
    return log;
  }
}
