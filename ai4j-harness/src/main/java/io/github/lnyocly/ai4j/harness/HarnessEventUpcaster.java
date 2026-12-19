package io.github.lnyocly.ai4j.harness;

/**
 * Pure function upgrading one durable {@link HarnessEventRecord} from an older
 * {@code schemaVersion} to the next schema version.
 *
 * <p>Upcasters are deterministic and idempotent: the same input record always
 * produces an equal output record, and they never rewrite physical persisted
 * event files or table rows. They are applied only on read, replay, and archive
 * restore boundaries through {@link HarnessEventUpcasterChain}.</p>
 */
public interface HarnessEventUpcaster {

    /** Schema version this upcaster accepts. */
    int fromVersion();

    /** Schema version this upcaster produces; must be greater than {@link #fromVersion()}. */
    int toVersion();

    /** Returns an upgraded copy of {@code event}; must not mutate the input record. */
    HarnessEventRecord upcast(HarnessEventRecord event);
}