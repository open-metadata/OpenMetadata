package org.openmetadata.service.ontology;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.macasaet.fernet.Key;
import com.macasaet.fernet.Token;
import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.NativeOntologyAssetCluster;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPage;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPageRequest;
import org.openmetadata.schema.api.data.NativeOntologyGraphPageSelection;
import org.openmetadata.schema.api.data.NativeOntologyGraphPageSelection.Kind;
import org.openmetadata.schema.api.data.NativeOntologyLoadedPrefix;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.ConceptAssetCount;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.LiveAsset;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyDAO;
import org.openmetadata.service.jdbi3.OntologyDAO.LineagePosition;
import org.openmetadata.service.jdbi3.OntologyDAO.PrefixLineageQuery;
import org.openmetadata.service.jdbi3.OntologyDAO.PrefixLineageRow;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO.AxiomPosition;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO.EdgeAxiomRow;
import org.openmetadata.service.ontology.NativeOntologyDataGraphPager.Cursor;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService.Cluster;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService.Link;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;

class NativeOntologyDataGraphPagerRequestTest {
  private static final NativeOntologyTopologyCursorCodec CODEC =
      new NativeOntologyTopologyCursorCodec(List.of(Key.generateKey()));
  private static final Access READER = new Access(null, null);
  private static final UUID ONTOLOGY = new UUID(0, 1000);
  private static final UUID HIDDEN_AXIOM = new UUID(0, 2000);
  private final NativeOntologyDataGraphService graph = mock(NativeOntologyDataGraphService.class);
  private final CollectionDAO dao = mock(CollectionDAO.class);
  private final OntologyReferenceDAO axioms = mock(OntologyReferenceDAO.class);
  private final OntologyDAO lineage = mock(OntologyDAO.class);
  private final OntologyConceptBindingStore store = mock(OntologyConceptBindingStore.class);

  NativeOntologyDataGraphPagerRequestTest() {
    when(dao.ontologyReferenceDAO()).thenReturn(axioms);
    when(dao.ontologyDAO()).thenReturn(lineage);
    when(store.revisions(anyCollection())).thenAnswer(call -> revisions(call.getArgument(0)));
  }

  @Test
  void aForgedCursorNamingAHiddenAxiomGetsTheSameRefusalAsRandomBytes() {
    final var loaded = List.of(prefix(1, null));
    givenVisible(1, 1);
    when(axioms.findPropertyEdgeAxiomPosition(eq(ONTOLOGY), anyList(), eq(HIDDEN_AXIOM)))
        .thenReturn(new EdgeAxiomRow("confidentialAxiom", HIDDEN_AXIOM, "{}"));
    final String random = refusal(pager(), loaded, randomToken());
    for (final String forged : forgedTokens(digest(loaded))) {
      assertEquals(random, refusal(pager(), loaded, forged));
    }
  }

  @Test
  void aTokenTheServerKeySealedGetsTheRandomBytesRefusalBeforeAnyRead() {
    final var serverKey = Key.generateKey();
    final var loaded = List.of(prefix(1, null));
    final var cursor = semanticAt(digest(loaded), HIDDEN_AXIOM);
    final var sealed =
        Token.generate(
                new SecureRandom(), serverKey, NativeOntologyTopologyCursorCodecTest.json(cursor))
            .serialise();
    final var rawKeyCodec = new NativeOntologyTopologyCursorCodec(List.of(serverKey));
    assertEquals(cursor, rawKeyCodec.decode(sealed, digest(loaded)));
    final var pager =
        unreadPager(NativeOntologyTopologyCursorCodec.forServerKeys(List.of(serverKey)));
    assertEquals(refusal(pager, loaded, randomToken()), refusal(pager, loaded, sealed));
  }

  @Test
  void withoutAServerKeyAContinuedTopologyIssuesACursorTheNextRequestAccepts() {
    final var loaded = List.of(prefix(1, new UUID(0, 999)));
    givenVisible(1, 1);
    final var scanned = edge(new UUID(0, 11), new UUID(0, 12));
    final var continued = edge(new UUID(0, 13), new UUID(0, 14));
    givenLineageInTwoBatches(scanned, continued);
    final var pager = pager(NativeOntologyTopologyCursorCodec.forServerKeys(null));
    final var first = pager.page(READER, ONTOLOGY, request(loaded, clusters(0, 12)));
    final var after = first.getTopology().getAfter();
    final var next = pager.page(READER, ONTOLOGY, request(first.getLoaded(), topology(after)));
    assertEquals(List.of(scanned), first.getTopology().getLineageEdges());
    assertEquals(List.of(continued), next.getTopology().getLineageEdges());
    assertNull(next.getTopology().getAfter());
  }

  @Test
  void declaredPropertyEdgesAreReturnedOnceWhileLineageStillHasPages() {
    final var loaded = List.of(prefix(1, new UUID(0, 999)));
    givenVisible(1, 1);
    givenLineageInTwoBatches(
        edge(new UUID(0, 11), new UUID(0, 12)), edge(new UUID(0, 13), new UUID(0, 14)));
    givenPropertyLinks(1);
    final var pager = pager();
    final var first = pager.page(READER, ONTOLOGY, request(loaded, clusters(0, 12)));
    final var second =
        pager.page(
            READER, ONTOLOGY, request(first.getLoaded(), topology(first.getTopology().getAfter())));
    assertEquals(1, first.getTopology().getEdges().size());
    assertEquals(0, second.getTopology().getEdges().size());
    assertNull(second.getTopology().getAfter());
  }

  @Test
  void declaredPropertyEdgesPastOnePageContinueOnTheNextPage() {
    final var loaded = List.of(prefix(1, new UUID(0, 999)));
    givenVisible(1, 1);
    givenPropertyLinks(501);
    final var pager = pager();
    final var first = pager.page(READER, ONTOLOGY, request(loaded, clusters(0, 12)));
    final var second =
        pager.page(
            READER, ONTOLOGY, request(first.getLoaded(), topology(first.getTopology().getAfter())));
    assertEquals(500, first.getTopology().getEdges().size());
    assertEquals(1, second.getTopology().getEdges().size());
    assertEquals(
        URI.create("urn:property:500"),
        second.getTopology().getEdges().getFirst().getPropertyIri());
    assertNull(second.getTopology().getAfter());
  }

  @Test
  void aPropertyEditBetweenPagesAsksForARefreshInsteadOfSkippingEdges() {
    final var loaded = List.of(prefix(1, new UUID(0, 999)));
    givenVisible(1, 1);
    givenPropertyLinks(501);
    final var pager = pager();
    final var first = pager.page(READER, ONTOLOGY, request(loaded, clusters(0, 12)));
    givenPropertyLinks(502);
    final var next = request(first.getLoaded(), topology(first.getTopology().getAfter()));
    assertEquals(
        "The loaded graph changed. Refresh the graph.",
        assertThrows(PreconditionFailedException.class, () -> pager.page(READER, ONTOLOGY, next))
            .getMessage());
  }

  @Test
  void aRefusedCursorIsAnsweredBeforeAnyRead() {
    final var pager = unreadPager(CODEC);
    final var loaded = List.of(prefix(1, null));
    final var foreign = CODEC.encode(semanticAt(digest(new UUID(0, 9), loaded), HIDDEN_AXIOM));
    final var tokens = Stream.concat(forgedTokens(digest(loaded)).stream(), Stream.of(foreign));
    tokens.forEach(token -> refusal(pager, loaded, token));
  }

  @Test
  void anIssuedCursorWhoseAxiomNoLongerQualifiesAsksForARefresh() {
    final var loaded = List.of(prefix(1, null));
    givenVisible(1, 1);
    final var issued = CODEC.encode(semanticAt(digest(loaded), new UUID(0, 2001)));
    assertThrows(
        PreconditionFailedException.class,
        () -> pager().page(READER, ONTOLOGY, request(loaded, topology(issued))));
  }

  @Test
  void anIssuedCursorWhoseLastScannedLineagePairIsHiddenShowsNeitherAsset() {
    final var loaded = List.of(prefix(1, new UUID(0, 999)));
    givenVisible(1, 1);
    final UUID from = new UUID(0, 11);
    final UUID to = new UUID(0, 12);
    givenLineageEndingWithHiddenPair(from, to, new UUID(0, 21), new UUID(0, 22));
    final var page =
        pager()
            .page(READER, ONTOLOGY, request(loaded, topology(CODEC.encode(lineageOnly(loaded)))));
    assertEquals(
        List.of(new Edge().withFromEntity(from).withToEntity(to)),
        page.getTopology().getLineageEdges());
    final String decoded = base64Decoded(page.getTopology().getAfter());
    assertFalse(decoded.contains(new UUID(0, 21).toString()));
    assertFalse(decoded.contains(new UUID(0, 22).toString()));
    assertThrows(JsonParsingException.class, () -> JsonUtils.readTree(decoded));
  }

  @Test
  void aClampedClusterPageAdvertisesTheOffsetAfterItsClampedRanks() {
    final var loaded = IntStream.rangeClosed(1, 55).mapToObj(id -> prefix(id, null)).toList();
    givenVisible(1, 60);
    final var ranked =
        IntStream.rangeClosed(56, 60).mapToObj(id -> new ConceptAssetCount(id(id), 1)).toList();
    when(store.boundConcepts(ONTOLOGY, 5, 48)).thenReturn(ranked);
    when(store.countBoundConcepts(ONTOLOGY)).thenReturn(100);
    when(graph.clusters(any(), eq(ranked), eq(4)))
        .thenReturn(IntStream.rangeClosed(56, 59).mapToObj(id -> cluster(concept(id))).toList());
    final NativeOntologyDataGraphPage page =
        pager().page(READER, ONTOLOGY, request(loaded, clusters(48, 12)));
    assertEquals(59, page.getLoaded().size());
    assertEquals(53, page.getNextClusterOffset());
  }

  @Test
  void profileFactsAreComputedOnlyForTheClustersNotAlreadyLoaded() {
    final var loaded = List.of(prefix(1, null));
    givenVisible(1, 2);
    final var ranked = List.of(new ConceptAssetCount(id(1), 1), new ConceptAssetCount(id(2), 1));
    when(store.boundConcepts(ONTOLOGY, 2, 0)).thenReturn(ranked);
    when(store.countBoundConcepts(ONTOLOGY)).thenReturn(2);
    final var repeated = cluster(concept(1));
    final var fresh = cluster(concept(2));
    when(graph.clusters(any(), eq(ranked), eq(4))).thenReturn(List.of(repeated, fresh));
    final NativeOntologyDataGraphPage page =
        pager().page(READER, ONTOLOGY, request(loaded, clusters(0, 2)));
    assertEquals(1, page.getClusters().size());
    verify(graph).addProfileFacts(any(), eq(List.of(fresh)));
  }

  private NativeOntologyDataGraphPager pager() {
    return pager(CODEC);
  }

  private NativeOntologyDataGraphPager pager(final NativeOntologyTopologyCursorCodec codec) {
    return new NativeOntologyDataGraphPager(
        graph, dao, store, mock(OntologyConceptBindingService.class), codec);
  }

  private static NativeOntologyDataGraphPager unreadPager(
      final NativeOntologyTopologyCursorCodec codec) {
    return new NativeOntologyDataGraphPager(
        unread(NativeOntologyDataGraphService.class),
        unread(CollectionDAO.class),
        unread(OntologyConceptBindingStore.class),
        unread(OntologyConceptBindingService.class),
        codec);
  }

  private void givenPropertyLinks(final int count) {
    final Set<Link> links =
        IntStream.range(0, count)
            .mapToObj(index -> new Link(id(1), id(1), URI.create("urn:property:" + index)))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    when(graph.propertyLinks(any(), any(), anyMap())).thenReturn(links);
  }

  private void givenVisible(final int first, final int last) {
    final Map<UUID, OntologyConcept> concepts =
        IntStream.rangeClosed(first, last)
            .mapToObj(NativeOntologyDataGraphPagerRequestTest::concept)
            .collect(Collectors.toMap(OntologyConcept::getId, Function.identity()));
    when(graph.visibleConcepts(any(), anyList()))
        .thenAnswer(call -> present(concepts, call.getArgument(1)));
  }

  private void givenLineageEndingWithHiddenPair(
      final UUID from, final UUID to, final UUID hiddenFrom, final UUID hiddenTo) {
    final var rows =
        Stream.concat(
                IntStream.range(0, 499).mapToObj(index -> lineageRow(from, to, "seen" + index)),
                Stream.of(lineageRow(hiddenFrom, hiddenTo, "hiddenRelation")))
            .toList();
    when(lineage.listLineageForPrefixes(anyString(), anyString(), anyMap(), any()))
        .thenReturn(rows);
    when(graph.visibleAssets(any(), anyList()))
        .thenReturn(Map.of(from, new LiveAsset(from, "Mysql"), to, new LiveAsset(to, "Mysql")));
  }

  private void givenLineageInTwoBatches(final Edge scanned, final Edge continued) {
    final var first =
        IntStream.range(0, 500)
            .mapToObj(
                index -> lineageRow(scanned.getFromEntity(), scanned.getToEntity(), "seen" + index))
            .toList();
    final var second = lineageRow(continued.getFromEntity(), continued.getToEntity(), "later");
    final Map<LineagePosition, List<PrefixLineageRow>> batches =
        Map.of(LineagePosition.FIRST, first, first.getLast().position(), List.of(second));
    when(lineage.listLineageForPrefixes(anyString(), anyString(), anyMap(), any()))
        .thenAnswer(
            call ->
                batches.getOrDefault(call.<PrefixLineageQuery>getArgument(3).after(), List.of()));
    when(graph.visibleAssets(any(), anyList()))
        .thenReturn(
            Stream.of(scanned, continued)
                .flatMap(edge -> Stream.of(edge.getFromEntity(), edge.getToEntity()))
                .collect(Collectors.toMap(Function.identity(), id -> new LiveAsset(id, "Mysql"))));
  }

  private static List<String> forgedTokens(final String digest) {
    final var otherKey = new NativeOntologyTopologyCursorCodec(List.of(Key.generateKey()));
    return List.of(
        NativeOntologyTopologyCursorCodecTest.unsigned(semanticAt(digest, HIDDEN_AXIOM)),
        NativeOntologyTopologyCursorCodecTest.unsigned(semanticAt(digest, new UUID(0, 2001))),
        otherKey.encode(semanticAt(digest, HIDDEN_AXIOM)),
        tampered(CODEC.encode(semanticAt(digest, HIDDEN_AXIOM))));
  }

  private static String refusal(
      final NativeOntologyDataGraphPager pager,
      final List<NativeOntologyLoadedPrefix> loaded,
      final String token) {
    return assertThrows(
            BadRequestException.class,
            () -> pager.page(READER, ONTOLOGY, request(loaded, topology(token))))
        .getMessage();
  }

  private static <T> T unread(final Class<T> type) {
    return mock(
        type,
        call -> {
          throw new AssertionError("read " + call.getMethod().getName() + " before refusing");
        });
  }

  private static Map<UUID, OntologyConcept> present(
      final Map<UUID, OntologyConcept> concepts, final List<UUID> ids) {
    final Map<UUID, OntologyConcept> visible = new LinkedHashMap<>();
    ids.stream().filter(concepts::containsKey).forEach(id -> visible.put(id, concepts.get(id)));
    return visible;
  }

  private static Map<UUID, Long> revisions(final Collection<UUID> ids) {
    return ids.stream().distinct().collect(Collectors.toMap(Function.identity(), id -> 0L));
  }

  private static Cursor semanticAt(final String digest, final UUID axiom) {
    return new Cursor(
        1,
        digest,
        new AxiomPosition("", axiom.toString()),
        0,
        LineagePosition.FIRST,
        false,
        true,
        0,
        "");
  }

  private static Cursor lineageOnly(final List<NativeOntologyLoadedPrefix> loaded) {
    return new Cursor(
        1, digest(loaded), AxiomPosition.FIRST, 0, LineagePosition.FIRST, true, false, 0, "");
  }

  private static String digest(final List<NativeOntologyLoadedPrefix> loaded) {
    return digest(ONTOLOGY, loaded);
  }

  private static String digest(final UUID ontology, final List<NativeOntologyLoadedPrefix> loaded) {
    return NativeOntologyDataGraphPager.digest(ontology, loaded);
  }

  private static String randomToken() {
    final byte[] bytes = new byte[96];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().encodeToString(bytes);
  }

  private static String tampered(final String token) {
    final byte[] bytes = Base64.getUrlDecoder().decode(token);
    bytes[bytes.length / 2] ^= 1;
    return Base64.getUrlEncoder().encodeToString(bytes);
  }

  private static String base64Decoded(final String token) {
    return new String(Base64.getUrlDecoder().decode(token), UTF_8);
  }

  private static NativeOntologyDataGraphPageRequest request(
      final List<NativeOntologyLoadedPrefix> loaded, final NativeOntologyGraphPageSelection page) {
    return new NativeOntologyDataGraphPageRequest().withLoaded(loaded).withPage(page);
  }

  private static NativeOntologyGraphPageSelection topology(final String after) {
    return new NativeOntologyGraphPageSelection().withKind(Kind.TOPOLOGY).withAfter(after);
  }

  private static NativeOntologyGraphPageSelection clusters(final int offset, final int limit) {
    return new NativeOntologyGraphPageSelection()
        .withKind(Kind.CLUSTERS)
        .withOffset(offset)
        .withLimit(limit);
  }

  private static PrefixLineageRow lineageRow(final UUID from, final UUID to, final String type) {
    return new PrefixLineageRow(from.toString(), to.toString(), "table", "table", type);
  }

  private static Edge edge(final UUID from, final UUID to) {
    return new Edge().withFromEntity(from).withToEntity(to);
  }

  private static Cluster cluster(final OntologyConcept concept) {
    return new Cluster(
        concept, new NativeOntologyAssetCluster().withAssetCount(1).withAssets(List.of()));
  }

  private static NativeOntologyLoadedPrefix prefix(final long concept, final UUID through) {
    return new NativeOntologyLoadedPrefix()
        .withConceptId(id(concept))
        .withBindingRevision(0L)
        .withThroughAssetId(through);
  }

  private static OntologyConcept concept(final long concept) {
    return new OntologyConcept()
        .withId(id(concept))
        .withIri(URI.create("urn:concept:" + concept))
        .withOntology(new EntityReference().withId(ONTOLOGY).withType("ontology"));
  }

  private static UUID id(final long concept) {
    return new UUID(0, concept);
  }
}
