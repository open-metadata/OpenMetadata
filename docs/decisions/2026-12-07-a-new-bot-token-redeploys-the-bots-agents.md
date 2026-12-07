# A token issued to a bot redeploys the deployed agents that run as that bot

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IngestionPipelineRepositoryTest#aNewBotTokenRedeploysTheDeployedAgentsOfThatBot`
- **Related:** open-metadata/openmetadata-collate#6363, open-metadata/OpenMetadata#24806, open-metadata/OpenMetadata#31848

## Context

The server renders an agent's workflow config, bot JWT included, and the runner stores it when the
agent is deployed: the Kubernetes client in a ConfigMap, the Argo client in the CronWorkflow spec,
Airflow in the DAG config file. A scheduled run starts from that stored copy and never calls back to
the server for it. A manual run builds a fresh config from the current token, so only the schedule
went stale.

Issuing a bot a new token wrote the bot user and nothing else. Once the server stopped accepting the
old token, every scheduled run of that bot's agents failed to authenticate until something
redeployed the agent, while Run Now on the same agent worked.

Two ways out were weighed:

1. **Store a reference instead of the token.** A Kubernetes Secret that the pod reads at start, kept
   current by the server. Every scheduled run would then read the current token, but the runner image
   has to splice the token into the config, the server needs permission to write Secrets in the
   runner's namespace (today the Argo client only talks to the Argo Server), and a hybrid runner in
   another cluster needs the same. That is an image, RBAC and Helm change for every deployment.
2. **Redeploy on a new token.** The deploy path already renders the current token. The
   `regenerate-bot-tokens` command, used after a signing-key change, already redeploys every deployed
   agent for the same reason.

## Decision

**When a bot is issued a new token through the API, the deployed agents that run as that bot are
deployed again**, after the token commits and off the request thread
(`IngestionPipelineRepository.redeployPipelinesOfBotUser`). The entry points are the two
`generateToken` endpoints and a bot PUT that issues a token (a bot that had none, e.g. after a
revoke).

- An agent runs as the bot `OpenMetadataConnectionBuilder.getBotFromPipeline` names for its type, or
  as the ingestion bot when no such bot exists, the same fallback the connection builder applies.
- A revoke redeploys nothing: the server rejects the old token anyway, and the next token issued
  redeploys.
- Each agent is read again just before its deploy, so one deleted, undeployed or edited while the
  others were redeployed is skipped or deployed as it now stands.
- One agent's failed redeploy is logged with its pipeline and a short reason (the runner's message
  only when it is too short to hold a token), and does not stop the others. That agent keeps its
  old token until it is redeployed.

## Consequences

- Rotating a bot's token reaches its scheduled agents on every runner that goes through
  `deployPipeline`, including a hybrid runner reached through the deploy relay.
- A token that expires is not covered by itself: the stored token and the deployed one are the same
  value, so manual runs fail too, and the token issued to replace it redeploys.
- The cost is one deploy per deployed agent of the bot per new token. The ingestion bot runs most
  agents, so its rotation redeploys most of them; rotation is a rare administrative action.
- Agents left stale by a rotation before this change are healed by the next token issued to their
  bot, or by the existing `deploy-pipelines` and `regenerate-bot-tokens` commands.
- The bulk regenerators (`BotTokenRegenerator`) do not trigger this: their callers already redeploy
  every deployed agent, and a second, concurrent redeploy of the same agents would race them.
- Revisit if runners resolve the token at run start (option 1); the redeploy then has nothing left
  to refresh.
