# A data product accepts assets from its domain's whole subtree

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** karanh37
- **Guard:** `RuleEngineTest#assetInASubdomainOfTheDataProductDomainSatisfiesTheDomainRule`,
  `DataProductResourceIT` (`test_subdomainAssetJoinsParentDomainDataProduct`,
  `test_domainChangeRehomesSubdomainAssets`, `test_domainWideningKeepsCoveredSubdomainAssets`,
  `test_domainPageMoveWithinSubtreeKeepsDataProduct`,
  `test_hardDeletingSubdomainDetachesParentDomainDataProduct`,
  `test_hardDeletingSubdomainKeepsDataProductTheContainerStillMatches`,
  `test_forgedDomainFqnCannotBypassTheDomainRule`),
  `DomainFilterUtils.test.ts`, `dataProductAPI.test.ts`
- **Related:** #37376

## Context
With "Data Product Domain Validation" enabled, a data product took only assets assigned directly
to one of its domains, while the domain's Assets tab counts every asset in its subdomains. A parent
domain's data product could not hold assets its own domain page lists.

## Decision
An asset satisfies the rule when one of its effective domains is one of the data product's domains
or a subdomain of one, at any depth, by FQN ancestry (`DomainRepository.isWithinAnyDomain`). The
reverse does not hold: a subdomain's data product does not accept an asset of its parent domain,
and a domain whose name merely shares a prefix is not a subdomain. The FQNs compared are the stored
ones, resolved by id; an FQN carried in the request body is never trusted.

Every path that applies the rule uses that one check: the rule operation (`LogicOps`), the
detach-on-domain-change mirror (`DataProductRepository#conflicts`), the Add Assets picker
(`getQueryFilterToIncludeDomain`), and the asset page's data-product picker
(`fetchDataProductsElasticSearch`, which widens the asset's domains to their ancestors).

Paths that re-home or strip an asset's domain keep the rule true for subtree assets:
- moving a data product to another domain leaves an asset alone when it sits, by its own domain or an
  inherited one, in an old subdomain the new domains still cover; every other asset leaves the old
  domains and each old subdomain it holds (and only those, with their domain lineage) and joins the
  new domains, so an asset never ends up in two domains;
- hard-deleting a domain, once its edges are gone, detaches from each of its former assets and their
  inheriting descendants the data products their effective domains (remaining own, or now
  inherited) no longer match. It does so only when a surviving ancestor domain holds a data
  product, the one case where a subtree asset can keep a data product past the cascade.

## Consequences
A data product can be scoped to a parent domain and collect assets owned by teams' subdomains.
Code that compares asset and data-product domains must go through `isWithinAnyDomain`, never an id
equality or `Collections.disjoint`. Making the rule exact-match again requires reverting every path
above together and a migration for assignments made under this rule.
