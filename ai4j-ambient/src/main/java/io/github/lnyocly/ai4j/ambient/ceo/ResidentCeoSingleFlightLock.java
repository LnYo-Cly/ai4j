package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-{@code ${projectId}:${personId}} single-flight serialization for Resident CEO wakeups.
 *
 * <p>Concurrent wakeups for the same project and person execute serially while different
 * projects or persons never block each other and never share state.</p>
 */
public final class ResidentCeoSingleFlightLock {

    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<String, ReentrantLock>();

    /** Executes {@code work} under the exclusive lock for {@code profile.key()}. */
    public <T> T runExclusive(ResidentCeoProfile profile, ResidentCeoWork<T> work) {
        if (profile == null || !profile.hasIdentity()) {
            throw new IllegalArgumentException("profile with projectId and personId is required");
        }
        if (work == null) {
            throw new IllegalArgumentException("work is required");
        }
        String key = profile.key();
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            return work.run();
        } finally {
            lock.unlock();
        }
    }

    /** Returns true when a wakeup is currently executing for the given profile. */
    public boolean isActive(ResidentCeoProfile profile) {
        if (profile == null || !profile.hasIdentity()) {
            return false;
        }
        ReentrantLock lock = locks.get(profile.key());
        return lock != null && lock.isLocked();
    }

    private ReentrantLock lockFor(String key) {
        ReentrantLock existing = locks.get(key);
        if (existing != null) {
            return existing;
        }
        ReentrantLock created = new ReentrantLock();
        ReentrantLock raced = locks.putIfAbsent(key, created);
        return raced != null ? raced : created;
    }

    /** Work item executed inside the single-flight lock. */
    public interface ResidentCeoWork<T> {
        T run();
    }

    /** Returns a list of isolation keys that currently hold a lock. */
    public List<String> lockedKeys() {
        List<String> keys = new ArrayList<String>();
        for (Map.Entry<String, ReentrantLock> entry : locks.entrySet()) {
            if (entry.getValue().isLocked()) {
                keys.add(entry.getKey());
            }
        }
        return keys;
    }

    /** Normalizes an isolation key for callers that build keys from raw inputs. */
    public static String normalizeKey(String projectId, String personId) {
        return AmbientSupport.trimToNull(projectId) + ":" + AmbientSupport.trimToNull(personId);
    }
}
