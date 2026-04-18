package com.novibe.common.data_sources;

import org.springframework.stereotype.Service;

import java.util.function.Predicate;

@Service
public class HostsOverrideListsLoader extends ListLoader<HostsOverrideListsLoader.BypassRoute> {

    public record BypassRoute(String ip, String website) {
    }

    @Override
    protected String listType() {
        return "Override";
    }

    @Override
    protected Predicate<String> filterRelatedLines() {
        return line -> {
            if (line == null) return false;
            String trimmed = line.strip();
            return !trimmed.isEmpty()
                    && !trimmed.startsWith("#")
                    && !HostsBlockListsLoader.isBlock(trimmed);
        };
    }

    @Override
    protected BypassRoute toObject(String line) {
        String[] parts = line.strip().split("\\s+", 2);
        if (parts.length < 2) {
            throw new IllegalArgumentException("Invalid override line: " + line);
        }
    
        String ip = parts[0];
        String website = removeWWW(parts[1].strip());
        return new BypassRoute(ip, website);
    }

}
