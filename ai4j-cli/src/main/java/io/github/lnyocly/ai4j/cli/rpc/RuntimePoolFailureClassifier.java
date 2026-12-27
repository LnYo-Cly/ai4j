package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.exception.AiAuthException;
import io.github.lnyocly.ai4j.exception.AiHttpException;
import io.github.lnyocly.ai4j.exception.AiRateLimitException;
import io.github.lnyocly.ai4j.exception.AiServerErrorException;
import io.github.lnyocly.ai4j.exception.AiTimeoutException;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * Failure taxonomy classifier and runtime pool attribute helpers for {@link RuntimePoolRouter}.
 */
final class RuntimePoolFailureClassifier {

    private RuntimePoolFailureClassifier() {
    }

    static RuntimePoolRouter.FailureKind classify(Throwable error) {
        if (error == null) {
            return RuntimePoolRouter.FailureKind.NON_ROUTING_ERROR;
        }
        Throwable cursor = error;
        int depth = 0;
        boolean sawTransient = false;
        boolean sawNonRouting = false;
        while (cursor != null && depth < 8) {
            if (cursor instanceof InterruptedException
                    || cursor instanceof CancellationException
                    || cursor instanceof LocalWorkerRuntimeSupport.WorkerCancelledException) {
                return RuntimePoolRouter.FailureKind.NON_ROUTING_ERROR;
            }
            String msg = cursor.getMessage();
            String lower = msg == null ? "" : msg.toLowerCase(Locale.ROOT);

            if (isQuotaMessage(lower)) {
                return RuntimePoolRouter.FailureKind.QUOTA_EXHAUSTED;
            }
            if (cursor instanceof AiAuthException) {
                return RuntimePoolRouter.FailureKind.AUTH_EXPIRED;
            }
            if (cursor instanceof AiRateLimitException) {
                return RuntimePoolRouter.FailureKind.RATE_LIMITED;
            }
            if (cursor instanceof AiHttpException) {
                int code = ((AiHttpException) cursor).getStatusCode();
                if (code == 402) {
                    return RuntimePoolRouter.FailureKind.QUOTA_EXHAUSTED;
                }
                if (code == 401 || code == 403) {
                    return RuntimePoolRouter.FailureKind.AUTH_EXPIRED;
                }
                if (code == 429 || code == 529) {
                    return RuntimePoolRouter.FailureKind.RATE_LIMITED;
                }
                if (code == 408 || (code >= 500 && code <= 504)) {
                    sawTransient = true;
                } else if (code == 400 || code == 404 || code == 422) {
                    sawNonRouting = true;
                }
            }
            if (cursor instanceof AiTimeoutException || cursor instanceof AiServerErrorException
                    || cursor instanceof SocketTimeoutException || cursor instanceof ConnectException
                    || cursor instanceof EOFException || cursor instanceof SocketException
                    || cursor instanceof UnknownHostException) {
                sawTransient = true;
            }
            if (isAuthMessage(lower)) {
                return RuntimePoolRouter.FailureKind.AUTH_EXPIRED;
            }
            if (isRateLimitMessage(lower)) {
                return RuntimePoolRouter.FailureKind.RATE_LIMITED;
            }
            if (isNonRoutingMessage(lower)) {
                sawNonRouting = true;
            } else if (isTransientMessage(lower)) {
                sawTransient = true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        if (sawNonRouting && !sawTransient) {
            return RuntimePoolRouter.FailureKind.NON_ROUTING_ERROR;
        }
        return sawTransient
                ? RuntimePoolRouter.FailureKind.TRANSIENT_FAILURE
                : RuntimePoolRouter.FailureKind.NON_ROUTING_ERROR;
    }

    static String poolGroupOf(Map<String, Object> entry) {
        String pg = entry == null ? null : safeTrim(entry.get("poolGroup"));
        return pg != null ? pg : "default";
    }

    static int maxConcurrentOf(Map<String, Object> entry) {
        String id = entry == null ? null : safeTrim(entry.get("id"));
        int fallback = "sdk-default".equals(id) ? 4 : 2;
        return Math.max(1, intField(entry, "maxConcurrent", fallback));
    }

    static int weightOf(Map<String, Object> entry) {
        return Math.max(1, Math.min(1000, intField(entry, "weight", 100)));
    }

    static int tierOf(Map<String, Object> entry) {
        return Math.max(1, Math.min(9, intField(entry, "tier", 5)));
    }

    static boolean enabledOf(Map<String, Object> entry) {
        if (entry == null || !entry.containsKey("enabled") || entry.get("enabled") == null) {
            return true;
        }
        Object v = entry.get("enabled");
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        return !"false".equalsIgnoreCase(String.valueOf(v).trim());
    }

    static List<String> tagsOf(Map<String, Object> entry) {
        if (entry == null || !(entry.get("tags") instanceof List)) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (List<?>) entry.get("tags")) {
            String s = safeTrim(item);
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    static Map<String, Object> findById(List<Map<String, Object>> instances, String id) {
        if (instances == null || id == null) {
            return null;
        }
        for (Map<String, Object> inst : instances) {
            if (inst != null && id.equals(safeTrim(inst.get("id")))) {
                return inst;
            }
        }
        return null;
    }

    static boolean isBuiltin(Map<String, Object> inst) {
        return Boolean.TRUE.equals(inst.get("builtin")) || "sdk-default".equals(safeTrim(inst.get("id")));
    }

    static String safeError(Throwable t) {
        if (t == null) {
            return "unknown error";
        }
        String msg = t.getMessage();
        String text = (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg.trim();
        return text.length() <= 240 ? text : (text.substring(0, 240) + "...");
    }

    static String safeTrim(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    private static boolean isQuotaMessage(String lower) {
        return lower.contains("insufficient_quota")
                || lower.contains("quota exceeded")
                || lower.contains("quota_exceeded")
                || lower.contains("credit balance")
                || lower.contains("billing")
                || containsHttpCode(lower, 402);
    }

    private static boolean isAuthMessage(String lower) {
        return lower.contains("invalid_api_key")
                || lower.contains("invalid api key")
                || lower.contains("invalid x-api-key")
                || lower.contains("unauthorized")
                || lower.contains("authentication")
                || lower.contains("token expired")
                || lower.contains("expired token")
                || containsHttpCode(lower, 401)
                || containsHttpCode(lower, 403);
    }

    private static boolean isRateLimitMessage(String lower) {
        return lower.contains("rate limit")
                || lower.contains("rate_limit")
                || lower.contains("too many requests")
                || lower.contains("overloaded")
                || containsHttpCode(lower, 429)
                || containsHttpCode(lower, 529);
    }

    private static boolean isTransientMessage(String lower) {
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("fetch failed")
                || lower.contains("connection_error")
                || lower.contains("stream was reset")
                || lower.contains("rst_stream")
                || lower.contains("goaway")
                || lower.contains("connection reset")
                || lower.contains("connection refused")
                || lower.contains("broken pipe")
                || lower.contains("eof")
                || lower.contains("socket")
                || lower.contains("service unavailable")
                || lower.contains("bad gateway")
                || lower.contains("gateway timeout")
                || containsHttpCode(lower, 500)
                || containsHttpCode(lower, 502)
                || containsHttpCode(lower, 503)
                || containsHttpCode(lower, 504);
    }

    private static boolean isNonRoutingMessage(String lower) {
        return lower.contains("context_length_exceeded")
                || lower.contains("maximum context length")
                || containsHttpCode(lower, 400)
                || containsHttpCode(lower, 404)
                || containsHttpCode(lower, 422);
    }

    private static boolean containsHttpCode(String text, int code) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String needle = String.valueOf(code);
        int idx = text.indexOf(needle);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !Character.isDigit(text.charAt(idx - 1));
            int end = idx + needle.length();
            boolean rightOk = end >= text.length() || !Character.isDigit(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            idx = text.indexOf(needle, idx + 1);
        }
        return false;
    }

    private static int intField(Map<String, Object> map, String key, int fallback) {
        if (map == null || !map.containsKey(key) || map.get(key) == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
