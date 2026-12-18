package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Project-isolated registry of Resident CEO profiles and session history keyed by
 * {@code (projectId, personId)}. Switching projects registers or loads a distinct profile
 * without overwriting any other project's profile or history.
 */
public final class ResidentCeoProfileRegistry {

    private final ConcurrentHashMap<String, ResidentCeoProfile> profiles =
            new ConcurrentHashMap<String, ResidentCeoProfile>();
    private final ConcurrentHashMap<String, List<String>> historyByKey =
            new ConcurrentHashMap<String, List<String>>();

    /** Registers or replaces the profile isolated to its own {@code (projectId, personId)} key. */
    public ResidentCeoProfile register(ResidentCeoProfile profile) {
        if (profile == null || !profile.hasIdentity()) {
            throw new IllegalArgumentException("profile with projectId and personId is required");
        }
        profiles.put(profile.key(), profile);
        return profile;
    }

    public ResidentCeoProfile get(String projectId, String personId) {
        return profiles.get(ResidentCeoSingleFlightLock.normalizeKey(projectId, personId));
    }

    public int size() {
        return profiles.size();
    }

    /** Records an observation only inside the exact project/person isolation key. */
    public void appendHistory(ResidentCeoProfile profile, String entry) {
        if (profile == null || !profile.hasIdentity()) {
            throw new IllegalArgumentException("profile with projectId and personId is required");
        }
        String key = profile.key();
        List<String> existing = historyByKey.get(key);
        if (existing == null) {
            List<String> created = new ArrayList<String>();
            List<String> raced = historyByKey.putIfAbsent(key, created);
            existing = raced != null ? raced : created;
        }
        synchronized (existing) {
            existing.add(AmbientSupport.emptyToEmpty(entry));
        }
    }

    public List<String> history(ResidentCeoProfile profile) {
        if (profile == null || !profile.hasIdentity()) {
            return new ArrayList<String>();
        }
        List<String> existing = historyByKey.get(profile.key());
        if (existing == null) {
            return new ArrayList<String>();
        }
        synchronized (existing) {
            return new ArrayList<String>(existing);
        }
    }

    public Map<String, ResidentCeoProfile> snapshot() {
        return new LinkedHashMap<String, ResidentCeoProfile>(profiles);
    }
}
