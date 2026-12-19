package io.github.lnyocly.ai4j.harness;

import java.util.LinkedHashMap;

/** Fallback persistence paths for execution outcome finalization. */
final class HarnessOutcomePersistenceSupport {

    private HarnessOutcomePersistenceSupport() {
    }

    static final class AdapterCleanup {
        final HarnessAdapterState state;
        final Error error;

        private AdapterCleanup(HarnessAdapterState state, Error error) {
            this.state = state;
            this.error = error;
        }
    }

    static AdapterCleanup closeAdapterSession(HarnessExecutionAdapterSession session) {
        HarnessAdapterState state = null;
        Error error = null;
        try {
            state = session.snapshot();
        } catch (RuntimeException ignored) {
            // The execution result remains authoritative when an adapter
            // cannot export a late recovery snapshot.
        } catch (Error failure) {
            error = failure;
        }
        try {
            session.close();
        } catch (RuntimeException ignored) {
            // Resource cleanup must not hide the durable outcome.
        } catch (Error failure) {
            if (error == null) {
                error = failure;
            }
        }
        return new AdapterCleanup(state, error);
    }

    static final class Recovery {
        final ExecutionRecord record;
        final String errorMessage;

        private Recovery(ExecutionRecord record, String errorMessage) {
            this.record = record;
            this.errorMessage = errorMessage;
        }
    }

    static final class PersistResult {
        final ExecutionRecord persisted;
        final Recovery recovery;

        private PersistResult(ExecutionRecord persisted, Recovery recovery) {
            this.persisted = persisted;
            this.recovery = recovery;
        }
    }

    static PersistResult persist(HarnessCommandGateway gateway,
                                 ExecutionRecord claimed,
                                 HarnessExecutionOutcome outcome) {
        try {
            return new PersistResult(gateway.persistExecutionOutcome(outcome), null);
        } catch (RuntimeException failure) {
            ExecutionRecord degraded = retryDegraded(gateway, outcome);
            if (degraded != null) {
                return new PersistResult(degraded, null);
            }
            return new PersistResult(null, recover(gateway, claimed, failure));
        }
    }

    static ExecutionRecord retryDegraded(HarnessCommandGateway gateway,
                                         HarnessExecutionOutcome outcome) {
        try {
            return gateway.persistExecutionOutcome(outcome.toBuilder()
                    .checkpointState(new LinkedHashMap<String, Object>())
                    .sessionSnapshot(null)
                    .build());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static Recovery recover(HarnessCommandGateway gateway,
                            ExecutionRecord claimed,
                            RuntimeException persistenceFailure) {
        String reason = "execution outcome could not be persisted: " + failureMessage(persistenceFailure);
        ExecutionRecord minimalPersisted = null;
        try {
            minimalPersisted = gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.FAILED)
                    .error(reason)
                    .checkpointState(new LinkedHashMap<String, Object>())
                    .build());
        } catch (RuntimeException ignored) {
            // Fencing, lease loss, or store unavailability: defer to the
            // durable state below instead of overwriting another owner.
        }
        if (minimalPersisted != null) {
            return new Recovery(minimalPersisted, reason);
        }
        ExecutionRecord durable = null;
        try {
            durable = gateway.markExecutionUnknownIfLeaseLost(
                    claimed.getExecutionId(), claimed.getLeaseId(), claimed.getFencingToken(),
                    claimed.getWorkerId(), reason);
        } catch (RuntimeException ignored) {
            // A newer worker may have reclaimed the execution, or the store
            // may be temporarily unavailable. The durable state remains
            // authoritative.
        }
        if (durable == null) {
            try {
                durable = gateway.getExecution(claimed.getExecutionId());
            } catch (RuntimeException ignored) {
                durable = null;
            }
        }
        return new Recovery(durable, reason);
    }

    static void persistErrorTerminal(HarnessCommandGateway gateway,
                                     ExecutionRecord claimed,
                                     String errorMessage) {
        boolean ownedByThisClaim = true;
        try {
            ExecutionRecord current = gateway.getExecution(claimed.getExecutionId());
            if (current != null && (!ExecutionStatus.RUNNING.equals(current.getStatus())
                    || current.getLeaseId() == null
                    || !current.getLeaseId().equals(claimed.getLeaseId())
                    || current.getFencingToken() != claimed.getFencingToken())) {
                ownedByThisClaim = false;
            }
        } catch (Throwable ignored) {
            // Attempt the minimal terminal write even if the store read failed.
        }
        if (!ownedByThisClaim) {
            return;
        }
        try {
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.FAILED)
                    .error(errorMessage)
                    .checkpointState(new LinkedHashMap<String, Object>())
                    .build());
            return;
        } catch (Throwable ignored) {
            // Fall through to the lease-loss recovery path below.
        }
        try {
            gateway.markExecutionUnknownIfLeaseLost(claimed.getExecutionId(), claimed.getLeaseId(),
                    claimed.getFencingToken(), claimed.getWorkerId(), errorMessage);
        } catch (Throwable ignored) {
            // A newer worker may have reclaimed the execution, or the store
            // may be unavailable; the original Error is rethrown by the caller.
        }
    }

    static String failureMessage(Throwable failure) {
        if (failure == null) {
            return "unknown failure";
        }
        StringBuilder message = new StringBuilder();
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth < 8) {
            String part = current.getMessage();
            if (part == null || part.trim().isEmpty()) {
                part = current.toString();
            }
            if (message.indexOf(part) < 0) {
                if (message.length() > 0) {
                    message.append(": ");
                }
                message.append(part);
            }
            current = current.getCause();
            depth += 1;
        }
        return message.length() == 0 ? failure.toString() : message.toString();
    }
}
