package org.openmetadata.it.util;

import java.util.List;
import java.util.UUID;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.service.Entity;

/**
 * Principals whose view access is cut by a policy, for tests that read another asset's neighbours.
 * Each is a bearer token and an optional impersonation header, so one principal drives both the REST
 * client and the MCP endpoint.
 */
public final class RestrictedCallers {
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final long USER_TOKEN_TTL_SECONDS = 3600;

  private RestrictedCallers() {}

  /** A principal: its bearer token, and the user it acts as when it impersonates. */
  public record Caller(String label, String token, String impersonate) {
    public String bearer() {
      return "Bearer " + token;
    }

    public OpenMetadataClient client() {
      OpenMetadataConfig.Builder config =
          OpenMetadataConfig.builder()
              .serverUrl(SdkClients.baseUrl())
              .accessToken(token)
              .readTimeout(300000)
              .writeTimeout(300000);
      if (impersonate != null) {
        config.header(IMPERSONATE_HEADER, impersonate);
      }
      return new OpenMetadataClient(config.build());
    }
  }

  public static Caller admin() {
    return new Caller(
        "admin",
        JwtAuthProvider.tokenFor(
            "admin@open-metadata.org",
            "admin@open-metadata.org",
            new String[] {"admin"},
            USER_TOKEN_TTL_SECONDS),
        null);
  }

  /** A user with the data consumer role, which no policy restricts further. */
  public static Caller ordinary(TestNamespace ns) {
    String name = ns.shortPrefix("ordinary");
    OpenMetadataClient admin = SdkClients.adminClient();
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(List.of(admin.roles().getByName("DataConsumer").getId())));
    ns.trackRoot(Entity.USER, user.getId());
    return of(user);
  }

  public static Caller of(User user) {
    return new Caller(
        user.getName(),
        JwtAuthProvider.tokenFor(
            user.getEmail(), user.getEmail(), new String[] {}, USER_TOKEN_TTL_SECONDS),
        null);
  }

  /** A user who may view everything except what {@code denyCondition} matches among {@code resource}. */
  public static User userDenied(
      TestNamespace ns, String prefix, String resource, String denyCondition) {
    return DenyPolicyPrincipals.userDeniedWhen(
        ns.shortPrefix(prefix), resource, MetadataOperation.VIEW_BASIC, denyCondition, ns);
  }

  public static Domain domain(TestNamespace ns, String name) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(name))
                    .withDomainType(DomainType.AGGREGATE)
                    .withDescription("Domain scope for a restricted caller"));
    return ns.trackRoot(Entity.DOMAIN, domain);
  }

  /** A user with only the domain-only role, in {@code domain}. */
  public static User domainOnlyUser(TestNamespace ns, Domain domain) {
    String name = ns.shortPrefix("domonly");
    OpenMetadataClient admin = SdkClients.adminClient();
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withRoles(List.of(admin.roles().getByName("DomainOnlyAccessRole").getId())));
    ns.trackRoot(Entity.USER, user.getId());
    return user;
  }

  /** A bot that may view everything except {@code resource} assets matching {@code denyCondition}. */
  public static Caller restrictedBot(TestNamespace ns, String resource, String denyCondition) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String botName = "rcbot" + ns.shortPrefix();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(botName + "_policy")
                    .withDescription("A bot that may not view some assets")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName(botName + "_view")
                                .withResources(List.of("All"))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.ALLOW),
                            new Rule()
                                .withName(botName + "_deny")
                                .withResources(List.of(resource))
                                .withOperations(List.of(MetadataOperation.VIEW_BASIC))
                                .withCondition(denyCondition)
                                .withEffect(Rule.Effect.DENY))));
    ns.trackRoot(Entity.POLICY, policy.getId());
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(botName + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    ns.trackRoot(Entity.ROLE, role.getId());
    User botUser = botUser(admin, botName, List.of(role.getId()));
    ns.trackRoot(Entity.USER, botUser.getId());
    Bot bot =
        admin
            .bots()
            .create(new CreateBot().withName(botName + "_bot").withBotUser(botUser.getName()));
    ns.trackRoot(Entity.BOT, bot.getId());
    return new Caller(botName, botToken(admin, botUser), null);
  }

  /** A bot allowed to impersonate, acting as {@code target}. */
  public static Caller impersonating(TestNamespace ns, User target) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String botName = "rcimp" + ns.shortPrefix();
    User botUser = botUser(admin, botName, List.of());
    ns.trackRoot(Entity.USER, botUser.getId());
    Bot bot =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(botName + "_bot")
                    .withBotUser(botUser.getName())
                    .withAllowImpersonation(true));
    ns.trackRoot(Entity.BOT, bot.getId());
    return new Caller(
        botName + " as " + target.getName(), botToken(admin, botUser), target.getName());
  }

  // JwtFilter names a bot after its email's local part, so the stored name must be that part.
  private static User botUser(OpenMetadataClient admin, String botName, List<UUID> roles) {
    return admin
        .users()
        .create(
            new CreateUser()
                .withName(botName)
                .withEmail(botName + "@test.com")
                .withIsBot(true)
                .withRoles(roles)
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
  }

  private static String botToken(OpenMetadataClient admin, User botUser) {
    return admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
  }
}
