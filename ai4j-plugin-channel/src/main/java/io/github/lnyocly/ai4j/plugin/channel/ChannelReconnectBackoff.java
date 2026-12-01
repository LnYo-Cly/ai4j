package io.github.lnyocly.ai4j.plugin.channel;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Exponential reconnect backoff calculator with upper-bound cap and configurable jitter.
 */
public final class ChannelReconnectBackoff {

    public static final long DEFAULT_INITIAL_DELAY_MS = 1_000L;
    public static final long DEFAULT_MAX_DELAY_MS = 60_000L;
    public static final double DEFAULT_MULTIPLIER = 2.0d;
    public static final double DEFAULT_JITTER_RATIO = 0.2d;

    private final long initialDelayMs;
    private final long maxDelayMs;
    private final double multiplier;
    private final double jitterRatio;
    private final DoubleSupplier randomSupplier;

    public ChannelReconnectBackoff() {
        this(
                DEFAULT_INITIAL_DELAY_MS,
                DEFAULT_MAX_DELAY_MS,
                DEFAULT_MULTIPLIER,
                DEFAULT_JITTER_RATIO,
                () -> ThreadLocalRandom.current().nextDouble()
        );
    }

    public ChannelReconnectBackoff(long initialDelayMs,
                                   long maxDelayMs,
                                   double multiplier,
                                   double jitterRatio) {
        this(
                initialDelayMs,
                maxDelayMs,
                multiplier,
                jitterRatio,
                () -> ThreadLocalRandom.current().nextDouble()
        );
    }

    public ChannelReconnectBackoff(long initialDelayMs,
                                   long maxDelayMs,
                                   double multiplier,
                                   double jitterRatio,
                                   DoubleSupplier randomSupplier) {
        if (initialDelayMs < 0L) {
            throw new IllegalArgumentException("initialDelayMs must be >= 0");
        }
        if (maxDelayMs < initialDelayMs) {
            throw new IllegalArgumentException("maxDelayMs must be >= initialDelayMs");
        }
        if (multiplier < 1.0d || Double.isNaN(multiplier) || Double.isInfinite(multiplier)) {
            throw new IllegalArgumentException("multiplier must be finite and >= 1.0");
        }
        if (jitterRatio < 0.0d || jitterRatio > 1.0d || Double.isNaN(jitterRatio)) {
            throw new IllegalArgumentException("jitterRatio must be within [0.0, 1.0]");
        }
        this.initialDelayMs = initialDelayMs;
        this.maxDelayMs = maxDelayMs;
        this.multiplier = multiplier;
        this.jitterRatio = jitterRatio;
        this.randomSupplier = randomSupplier == null
                ? () -> ThreadLocalRandom.current().nextDouble()
                : randomSupplier;
    }

    public static ChannelReconnectBackoff fixed(long delayMs) {
        return new ChannelReconnectBackoff(delayMs, delayMs, 1.0d, 0.0d, () -> 0.5d);
    }

    /**
     * Computes the backoff delay in milliseconds for a 1-based reconnect attempt number.
     */
    public long nextDelayMs(int attempt) {
        if (initialDelayMs == 0L || maxDelayMs == 0L) {
            return 0L;
        }
        int effectiveAttempt = Math.max(1, attempt);
        int exponent = Math.min(effectiveAttempt - 1, 30);
        double scaled = initialDelayMs * Math.pow(multiplier, exponent);
        long capped = scaled >= (double) maxDelayMs ? maxDelayMs : Math.round(scaled);
        if (jitterRatio <= 0.0d) {
            return Math.max(0L, capped);
        }
        double sample = randomSupplier.getAsDouble();
        if (Double.isNaN(sample) || sample < 0.0d) {
            sample = 0.0d;
        } else if (sample > 1.0d) {
            sample = 1.0d;
        }
        double factor = (1.0d - jitterRatio) + (2.0d * jitterRatio * sample);
        long jittered = Math.round(capped * factor);
        return Math.max(0L, Math.min(maxDelayMs, jittered));
    }

    public long getInitialDelayMs() {
        return initialDelayMs;
    }

    public long getMaxDelayMs() {
        return maxDelayMs;
    }

    public double getMultiplier() {
        return multiplier;
    }

    public double getJitterRatio() {
        return jitterRatio;
    }
}
