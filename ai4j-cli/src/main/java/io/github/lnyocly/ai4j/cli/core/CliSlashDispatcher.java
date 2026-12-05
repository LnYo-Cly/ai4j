package io.github.lnyocly.ai4j.cli.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Registry-backed slash command dispatcher removing monolithic if/else routing ladders from session runners.
 */
public final class CliSlashDispatcher<S> {

    @FunctionalInterface
    public interface Handler<S> {
        Result<S> handle(S state, String command, String argument) throws Exception;
    }

    public static final class Result<S> {
        private final S state;
        private final boolean exitRequested;

        private Result(S state, boolean exitRequested) {
            this.state = state;
            this.exitRequested = exitRequested;
        }

        public static <S> Result<S> stay(S state) {
            return new Result<S>(state, false);
        }

        public static <S> Result<S> exit(S state) {
            return new Result<S>(state, true);
        }

        public S getState() {
            return state;
        }

        public boolean isExitRequested() {
            return exitRequested;
        }
    }

    private final Map<String, Handler<S>> exactHandlers = new LinkedHashMap<String, Handler<S>>();
    private final Map<String, Handler<S>> argHandlers = new LinkedHashMap<String, Handler<S>>();

    public CliSlashDispatcher<S> onExact(String command, Handler<S> handler) {
        String key = normalizeCommandKey(command);
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        exactHandlers.put(key, handler);
        return this;
    }

    public CliSlashDispatcher<S> onCommand(String command, Handler<S> handler) {
        String key = normalizeCommandKey(command);
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        argHandlers.put(key, handler);
        return this;
    }

    public Result<S> dispatch(S state, String rawInput, Handler<S> fallback) throws Exception {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return Result.stay(state);
        }
        String trimmed = rawInput.trim();
        if (!trimmed.startsWith("/")) {
            return fallback == null ? Result.stay(state) : fallback.handle(state, "", trimmed);
        }
        String head = extractCommandHead(trimmed);
        String key = head.toLowerCase(Locale.ROOT);
        String arg = trimmed.length() > head.length() ? trimmed.substring(head.length()).trim() : "";

        if (arg.isEmpty()) {
            Handler<S> exact = exactHandlers.get(key);
            if (exact != null) {
                return exact.handle(state, key, "");
            }
        }
        Handler<S> withArgs = argHandlers.get(key);
        if (withArgs != null) {
            return withArgs.handle(state, key, arg);
        }
        return fallback == null ? Result.stay(state) : fallback.handle(state, key, arg);
    }

    private static String extractCommandHead(String trimmed) {
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                return trimmed.substring(0, i);
            }
        }
        return trimmed;
    }

    private static String normalizeCommandKey(String command) {
        if (command == null || command.trim().isEmpty()) {
            throw new IllegalArgumentException("command must not be blank");
        }
        String trimmed = command.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }
}
