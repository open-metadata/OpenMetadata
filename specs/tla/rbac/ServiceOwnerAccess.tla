------------------------ MODULE ServiceOwnerAccess ------------------------
\* Mirrors ServiceOwnerRoleIT and WorkflowTriggerPermissionsIT. The caller has
\* ServiceOwner throughout. A draft can become registered between POST and run.
VARIABLES owned, pipelineOwned, steward, serviceCreate, pipelineCreate,
          target, ownDraft, trusted, workflowDeny

Init ==
    /\ owned = FALSE
    /\ pipelineOwned \in BOOLEAN
    /\ steward \in BOOLEAN
    /\ serviceCreate = FALSE
    /\ pipelineCreate \in BOOLEAN
    /\ target \in {"unnamed", "draft"}
    /\ ownDraft \in BOOLEAN
    /\ trusted \in BOOLEAN
    /\ workflowDeny \in BOOLEAN

Next ==
    /\ UNCHANGED <<pipelineOwned, steward, pipelineCreate, ownDraft, trusted, workflowDeny>>
    /\ \/ /\ target = "draft" /\ target' = "registered"
          /\ UNCHANGED <<owned, serviceCreate>>
       \/ /\ owned' = ~owned /\ UNCHANGED <<target, serviceCreate>>
       \/ /\ serviceCreate' = ~serviceCreate /\ UNCHANGED <<target, owned>>

ServiceChanges == {"edit", "delete", "trigger"}
Manage == ServiceChanges \cup {"view"}
AgentOps == Manage \cup {"deploy", "create"}
StewardGrants == IF steward THEN {"view", "edit", "trigger"} ELSE {}
ServiceAllow == (IF owned THEN Manage ELSE {}) \cup StewardGrants
                \cup (IF serviceCreate THEN {"create"} ELSE {})
ServiceDeny == IF owned THEN {} ELSE ServiceChanges
AgentAllow == (IF owned THEN AgentOps ELSE {}) \cup StewardGrants
              \cup (IF pipelineOwned THEN AgentOps \ {"create"} ELSE {})
              \cup (IF pipelineCreate THEN {"create"} ELSE {})
AgentDeny == IF owned THEN {} ELSE ServiceChanges \cup {"deploy"}
Service == ServiceAllow \ ServiceDeny
Agent == AgentAllow \ AgentDeny

\* Type-level pipeline Create has no parent. A conditional grant cannot pass.
Registered == target = "registered"
DraftGrant == ~Registered /\ "create" \in Service
PostWithServiceGrant == trusted /\ ~workflowDeny /\ DraftGrant
StoredCredentials == trusted /\ Registered /\ "edit" \in Service
\* A draft without an applicable grant falls back to the original trigger.
\* A proposed name has no stored owner, so the role denies EditAll there.
NamedEditDenied == ~Registered \/ "edit" \in ServiceDeny
Trigger == trusted /\
    CASE ownDraft /\ DraftGrant -> TRUE
      [] target = "unnamed" /\ ~(ownDraft /\ DraftGrant) -> pipelineCreate
      [] OTHER -> ~NamedEditDenied /\ ("edit" \in Service \/ pipelineCreate)

OwnManagement == owned => (Manage \subseteq Service /\ AgentOps \subseteq Agent)
OtherChangesDenied == ~owned =>
    /\ Service \subseteq {"view", "create"}
    /\ Agent \subseteq {"view", "create"}
AdditiveView ==
    /\ ("view" \in Service) = (owned \/ steward)
    /\ ("view" \in Agent) = (owned \/ steward \/ pipelineOwned)
AdditiveCreate == (("create" \in Service) = serviceCreate)
                  /\ (("create" \in Agent) = (owned \/ pipelineCreate))
DraftAccess == ~Registered =>
    /\ PostWithServiceGrant = (trusted /\ ~workflowDeny /\ serviceCreate)
    /\ Trigger = (trusted /\ ((target = "unnamed" /\ pipelineCreate)
                             \/ (ownDraft /\ serviceCreate)))
    /\ ~StoredCredentials
RegisteredBoundary == Registered =>
    /\ ~PostWithServiceGrant
    /\ Trigger = (trusted /\ owned)
    /\ StoredCredentials = (trusted /\ owned)
ImpersonationRequired == ~trusted => ~(PostWithServiceGrant \/ Trigger \/ StoredCredentials)
=============================================================================
