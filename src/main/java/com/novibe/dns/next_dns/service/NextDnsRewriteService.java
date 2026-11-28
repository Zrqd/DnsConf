package com.novibe.dns.next_dns.service;

import com.novibe.common.data_sources.HostsOverrideListsLoader;
import com.novibe.common.util.Log;
import com.novibe.dns.next_dns.http.NextDnsRateLimitedApiProcessor;
import com.novibe.dns.next_dns.http.NextDnsRewriteClient;
import com.novibe.dns.next_dns.http.dto.request.CreateRewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.RewriteDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class NextDnsRewriteService {

    private static final int REWRITE_LIMIT = 500;

    private final NextDnsRewriteClient nextDnsRewriteClient;

    public Map<String, CreateRewriteDto> buildNewRewrites(List<HostsOverrideListsLoader.BypassRoute> overrides) {
        Map<String, CreateRewriteDto> rewriteDtos = new LinkedHashMap<>();
        overrides.forEach(route -> {
            String domain = normalizeDomain(route.website());
            rewriteDtos.putIfAbsent(domain, new CreateRewriteDto(domain, route.ip()));
        });
        return rewriteDtos;
    }

    public List<CreateRewriteDto> cleanupOutdated(Map<String, CreateRewriteDto> newRewriteRequests) {
        List<RewriteDto> existingRewrites = getExistingRewrites();
        Map<String, List<RewriteDto>> existingByDomain = new LinkedHashMap<>();
        for (RewriteDto existing : existingRewrites) {
            existingByDomain.computeIfAbsent(normalizeDomain(existing.name()), key -> new ArrayList<>())
                    .add(existing);
        }
        List<CreateRewriteDto> selected = new ArrayList<>();
        List<String> outdatedIds = new ArrayList<>();
        List<CreateRewriteDto> skipped = new ArrayList<>();
        int occupied = existingRewrites.size();
        Log.common("NextDNS rewrites: %s existing, limit %s, %s free slots"
                .formatted(occupied, REWRITE_LIMIT, Math.max(0, REWRITE_LIMIT - occupied)));

        // Reserve replacements first so new domains cannot consume their slots.
        for (CreateRewriteDto request : newRewriteRequests.values()) {
            List<RewriteDto> existing = existingByDomain.get(request.name());
            if (existing == null || existing.stream().anyMatch(r -> r.content().equals(request.content()))) {
                continue;
            }
            int afterReplacement = occupied - existing.size() + 1;
            if (afterReplacement <= REWRITE_LIMIT) {
                existing.stream().map(RewriteDto::id).forEach(outdatedIds::add);
                selected.add(request);
                occupied = afterReplacement;
            } else {
                skipped.add(request);
            }
        }

        for (CreateRewriteDto request : newRewriteRequests.values()) {
            if (existingByDomain.containsKey(request.name())) {
                continue;
            }
            if (occupied < REWRITE_LIMIT) {
                selected.add(request);
                occupied++;
            } else {
                skipped.add(request);
            }
        }

        Log.common("Prepared %s writes; %s domains skipped due to rewrite limit"
                .formatted(selected.size(), skipped.size()));
        skipped.forEach(request -> Log.common("Skipped rewrite (limit %s): %s -> %s"
                .formatted(REWRITE_LIMIT, request.name(), request.content())));

        if (!outdatedIds.isEmpty()) {
            Log.io("Removing %s outdated rewrites from NextDNS".formatted(outdatedIds.size()));
            NextDnsRateLimitedApiProcessor.callApi(outdatedIds, nextDnsRewriteClient::deleteRewriteById);
        }
        return List.copyOf(selected);
    }

    private static String normalizeDomain(String domain) {
        String normalized = domain.strip().toLowerCase(Locale.ROOT);
        return normalized.endsWith(".") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    public List<RewriteDto> getExistingRewrites() {
        Log.io("Fetching existing rewrites from NextDNS");
        return nextDnsRewriteClient.fetchRewrites();
    }

    public void saveRewrites(List<CreateRewriteDto> createRewriteDtos) {
        Log.io("Saving %s new rewrites to NextDNS...".formatted(createRewriteDtos.size()));
        NextDnsRateLimitedApiProcessor.callApi(createRewriteDtos, nextDnsRewriteClient::saveRewrite);
    }

    public void removeAll() {
        Log.io("Fetching existing rewrites from NextDNS");
        List<RewriteDto> list = nextDnsRewriteClient.fetchRewrites();
        List<String> ids = list.stream().map(RewriteDto::id).toList();
        Log.io("Removing rewrites from NextDNS");
        NextDnsRateLimitedApiProcessor.callApi(ids, nextDnsRewriteClient::deleteRewriteById);
    }

}
