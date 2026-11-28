package com.novibe.dns.next_dns.service;

import com.google.gson.Gson;
import com.novibe.App;
import com.novibe.common.data_sources.HostsOverrideListsLoader.BypassRoute;
import com.novibe.dns.next_dns.http.NextDnsRewriteClient;
import com.novibe.dns.next_dns.http.dto.request.CreateRewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.RewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.SingleRewriteResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.springframework.context.support.GenericApplicationContext;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class NextDnsRewriteServiceTest {
    private static GenericApplicationContext context;

    @BeforeAll
    static void initializeJsonMapper() {
        context = new GenericApplicationContext();
        context.registerBean(Gson.class, () -> new Gson());
        context.refresh();
        App.context = context;
    }

    @AfterAll
    static void closeContext() {
        context.close();
        App.context = null;
    }

    private final MemoryClient client = new MemoryClient();
    private final NextDnsRewriteService service = new NextDnsRewriteService(client);

    @Test
    void limits804RequestsTo500InSourceOrderAndLogsSkippedDomains() {
        var output = new ByteArrayOutputStream();
        var original = System.out;
        try (var capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            var prepared = prepare(routes(804));
            assertEquals(500, prepared.size());
            assertEquals("domain0.test", prepared.getFirst().name());
            assertEquals("domain499.test", prepared.getLast().name());
            service.saveRewrites(prepared);
        } finally {
            System.setOut(original);
        }
        assertEquals(500, client.existing.size());
        String log = output.toString(StandardCharsets.UTF_8);
        IntStream.range(500, 804).forEach(i -> assertTrue(log.contains("domain" + i + ".test")));
    }

    @Test
    void keepsExistingRecordsAndUsesOnlyRemainingCapacity() {
        seed(498);
        var prepared = prepare(routes(10));
        assertEquals(2, prepared.size());
        assertEquals(List.of("domain0.test", "domain1.test"), prepared.stream().map(CreateRewriteDto::name).toList());
        assertTrue(client.deleted.isEmpty());
        service.saveRewrites(prepared);
        assertEquals(500, client.existing.size());
    }

    @Test
    void reservesCapacityForChangedIpAtFullProfileBeforeAddingNewDomains() {
        seed(500);
        var prepared = prepare(List.of(
                new BypassRoute("1.2.3.4", "new.test"),
                new BypassRoute("5.6.7.8", "existing499.test")));
        assertEquals(List.of(new CreateRewriteDto("existing499.test", "5.6.7.8")), prepared);
        assertEquals(List.of("id499"), client.deleted);
        service.saveRewrites(prepared);
        assertEquals(500, client.existing.size());
        assertTrue(prepare(List.of(new BypassRoute("5.6.7.8", "existing499.test"))).isEmpty());
    }

    @Test
    void deduplicatesNormalizedDomainsAndKeepsFirstSourceIp() {
        var prepared = prepare(List.of(
                new BypassRoute("1.2.3.4", "Example.TEST."),
                new BypassRoute("5.6.7.8", "example.test")));
        assertEquals(List.of(new CreateRewriteDto("example.test", "1.2.3.4")), prepared);
    }

    @Test
    void countsEveryExistingRecordIncludingMultipleAnswersForOneDomain() {
        seed(498);
        client.existing.add(new RewriteDto("a", "same.test", "1.1.1.1"));
        client.existing.add(new RewriteDto("b", "same.test", "2.2.2.2"));
        var prepared = prepare(List.of(new BypassRoute("1.1.1.1", "same.test"),
                new BypassRoute("3.3.3.3", "new.test")));
        assertTrue(prepared.isEmpty());
        assertTrue(client.deleted.isEmpty());
    }

    @Test
    void replacesAllOutdatedAnswersOnceAndReusesFreedSlot() {
        seed(498);
        client.existing.add(new RewriteDto("a", "same.test", "1.1.1.1"));
        client.existing.add(new RewriteDto("b", "same.test", "2.2.2.2"));
        var prepared = prepare(List.of(new BypassRoute("3.3.3.3", "new.test"),
                new BypassRoute("4.4.4.4", "same.test")));
        assertEquals(2, prepared.size());
        assertEquals("same.test", prepared.getFirst().name());
        assertEquals(List.of("a", "b"), client.deleted);
        service.saveRewrites(prepared);
        assertEquals(500, client.existing.size());
    }

    @Test
    void repeatedRunDoesNotAddOrDeleteRecords() {
        seed(499);
        var routes = routes(3);
        service.saveRewrites(prepare(routes));
        assertTrue(prepare(routes).isEmpty());
        assertEquals(500, client.existing.size());
        assertTrue(client.deleted.isEmpty());
    }

    @Test
    void emptySourcePreservesExistingRewrites() {
        seed(500);
        assertTrue(prepare(List.of()).isEmpty());
        assertTrue(client.deleted.isEmpty());
    }

    private List<CreateRewriteDto> prepare(List<BypassRoute> routes) {
        return service.cleanupOutdated(service.buildNewRewrites(routes));
    }

    private List<BypassRoute> routes(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> new BypassRoute("1.2.3.4", "domain" + i + ".test")).toList();
    }

    private void seed(int count) {
        IntStream.range(0, count).forEach(i -> client.existing.add(
                new RewriteDto("id" + i, "existing" + i + ".test", "1.2.3.4")));
    }

    private static class MemoryClient extends NextDnsRewriteClient {
        private final List<RewriteDto> existing = new ArrayList<>();
        private final List<String> deleted = new ArrayList<>();

        @Override
        public List<RewriteDto> fetchRewrites() {
            return List.copyOf(existing);
        }

        @Override
        public SingleRewriteResponse deleteRewriteById(String id) {
            deleted.add(id);
            existing.removeIf(r -> r.id().equals(id));
            return null;
        }

        @Override
        public SingleRewriteResponse saveRewrite(CreateRewriteDto request) {
            assertTrue(existing.size() < 500, "Attempt to exceed NextDNS capacity");
            existing.add(new RewriteDto("new-" + existing.size(), request.name(), request.content()));
            return new SingleRewriteResponse();
        }
    }
}
