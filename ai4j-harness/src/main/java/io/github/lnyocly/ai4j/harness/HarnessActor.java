package io.github.lnyocly.ai4j.harness;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Identity used for attribution and authorization at the Harness boundary.
 *
 * <p>Wire compatibility preserves the {@code kind} string field, while all
 * authorization predicates strictly evaluate through {@link ActorKind}. Any
 * {@code null}, blank, or unrecognized {@code kind} resolves to
 * {@link ActorKind#UNKNOWN} and never satisfies any privileged predicate.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessActor {

    private String kind;
    private String id;
    private String displayName;

    public static HarnessActor of(ActorKind actorKind, String id) {
        return of(actorKind, id, id);
    }

    public static HarnessActor of(ActorKind actorKind, String id, String displayName) {
        ActorKind resolved = actorKind == null ? ActorKind.UNKNOWN : actorKind;
        return HarnessActor.builder()
                .kind(resolved.wireValue())
                .id(id)
                .displayName(displayName)
                .build();
    }

    public static HarnessActor agent(String id) {
        return of(ActorKind.AGENT, id);
    }

    public static HarnessActor human(String id) {
        return of(ActorKind.HUMAN, id);
    }

    public static HarnessActor owner(String id) {
        return of(ActorKind.OWNER, id);
    }

    public static HarnessActor system(String id) {
        return of(ActorKind.SYSTEM, id);
    }

    public static HarnessActor worker(String id) {
        return of(ActorKind.WORKER, id);
    }

    public static HarnessActor unknown(String id) {
        return of(ActorKind.UNKNOWN, id);
    }

    /** Controlled enum view of {@link #kind}; null/blank/unrecognized strings map strictly to {@link ActorKind#UNKNOWN}. */
    @JsonIgnore
    public ActorKind resolveKind() {
        return ActorKind.fromString(kind);
    }

    /** Alias for {@link #resolveKind()} for typed callers. */
    @JsonIgnore
    public ActorKind getActorKind() {
        return resolveKind();
    }

    @JsonIgnore
    public void setActorKind(ActorKind actorKind) {
        this.kind = (actorKind == null ? ActorKind.UNKNOWN : actorKind).wireValue();
    }

    @JsonIgnore
    public boolean isAgent() {
        return resolveKind() == ActorKind.AGENT;
    }

    @JsonIgnore
    public boolean isHuman() {
        return resolveKind() == ActorKind.HUMAN;
    }

    @JsonIgnore
    public boolean isOwner() {
        return resolveKind() == ActorKind.OWNER;
    }

    @JsonIgnore
    public boolean isHumanOrOwner() {
        return resolveKind().isHumanOrOwner();
    }

    @JsonIgnore
    public boolean isSystem() {
        return resolveKind() == ActorKind.SYSTEM;
    }

    @JsonIgnore
    public boolean isWorker() {
        return resolveKind() == ActorKind.WORKER;
    }

    @JsonIgnore
    public boolean isUnknown() {
        return resolveKind() == ActorKind.UNKNOWN;
    }

    /** Explicit fail-closed whitelist check for supervisory governance operations. */
    @JsonIgnore
    public boolean isPrivilegedSupervisor(boolean allowSystem) {
        return isHumanOrOwner() || (allowSystem && isSystem());
    }

    /** Custom Lombok builder extension allowing typed {@link ActorKind} assignment alongside wire strings. */
    public static class HarnessActorBuilder {
        public HarnessActorBuilder actorKind(ActorKind actorKind) {
            this.kind = (actorKind == null ? ActorKind.UNKNOWN : actorKind).wireValue();
            return this;
        }
    }
}
