package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.CrossChannelEscalationCoordinator;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Encodes and decodes escalation button callback tokens within strict platform byte limits
 * (such as Telegram's 64-byte {@code callback_data} limit), including {@code escalationId},
 * {@code expectedVersion}, and {@code overrideScope} ({@code ONE_SHOT_FIX} vs {@code STANDARD}).
 */
public final class CardCallbackCodec {

    public static final int DEFAULT_MAX_BYTES = 64;
    private static final String DIRECT_PREFIX = "c:";
    private static final String VERSIONED_PREFIX = "v:";
    private static final String INDEXED_PREFIX = "k:";

    public enum OverrideScope {
        STANDARD,
        ONE_SHOT_FIX;

        public static OverrideScope parse(String raw) {
            if (raw == null) {
                return STANDARD;
            }
            String normalized = raw.trim().toUpperCase(Locale.ROOT);
            if ("ONE_SHOT_FIX".equals(normalized) || "O".equals(normalized) || "ONCE".equals(normalized)) {
                return ONE_SHOT_FIX;
            }
            return STANDARD;
        }

        public String shortCode() {
            return this == ONE_SHOT_FIX ? "O" : "S";
        }
    }

    private final int maxBytes;
    private final AtomicLong sequence = new AtomicLong(0L);
    private final ConcurrentMap<String, CardOptionBinding> tokenToBinding =
            new ConcurrentHashMap<String, CardOptionBinding>();
    private final ConcurrentMap<String, String> bindingKeyToToken =
            new ConcurrentHashMap<String, String>();

    public CardCallbackCodec() {
        this(DEFAULT_MAX_BYTES);
    }

    public CardCallbackCodec(int maxBytes) {
        if (maxBytes < 16) {
            throw new IllegalArgumentException("maxBytes must be >= 16");
        }
        this.maxBytes = maxBytes;
    }

    /**
     * Registers card/option pairs and returns a token whose UTF-8 encoded length is guaranteed
     * not to exceed {@code maxBytes}.
     */
    public String encode(String cardId, String optionId) {
        String safeCard = ChannelHttpSupport.requireNonBlank(cardId, "cardId");
        String safeOption = ChannelHttpSupport.requireNonBlank(optionId, "optionId");
        String direct = DIRECT_PREFIX + safeCard + "|" + safeOption;
        if (!safeCard.contains("|") && !safeOption.contains("|") && utf8Length(direct) <= maxBytes) {
            return direct;
        }
        return encodeIndexed(new CardOptionBinding(safeCard, safeOption, null, 0L, OverrideScope.STANDARD));
    }

    /**
     * Encodes card/option metadata together with {@code escalationId}, {@code expectedVersion},
     * and {@code overrideScope} within {@code maxBytes}.
     */
    public String encode(String cardId,
                         String optionId,
                         String escalationId,
                         long expectedVersion,
                         OverrideScope overrideScope) {
        String safeCard = ChannelHttpSupport.requireNonBlank(cardId, "cardId");
        String safeOption = ChannelHttpSupport.requireNonBlank(optionId, "optionId");
        String safeEscalationId = ChannelHttpSupport.trimToNull(escalationId);
        long safeVersion = Math.max(0L, expectedVersion);
        OverrideScope safeScope = overrideScope == null ? OverrideScope.STANDARD : overrideScope;

        if (safeEscalationId == null && safeVersion == 0L && safeScope == OverrideScope.STANDARD) {
            return encode(safeCard, safeOption);
        }

        String escToken = safeEscalationId == null ? "" : safeEscalationId;
        String direct = VERSIONED_PREFIX + safeCard + "|" + safeOption + "|" + escToken + "|"
                + safeVersion + "|" + safeScope.shortCode();
        if (!safeCard.contains("|") && !safeOption.contains("|") && !escToken.contains("|")
                && utf8Length(direct) <= maxBytes) {
            return direct;
        }
        return encodeIndexed(new CardOptionBinding(safeCard, safeOption, safeEscalationId, safeVersion, safeScope));
    }

    public String encodeForCard(EscalationOptionCard card, EscalationOptionCard.EscalationOption option) {
        if (card == null || option == null) {
            throw new IllegalArgumentException("card and option must not be null");
        }
        OverrideScope scope = OverrideScope.parse(
                option.getOverrideScope() != null ? option.getOverrideScope() : card.getOverrideScope()
        );
        return encode(card.getCardId(), option.getOptionId(), card.getEscalationId(), card.getExpectedVersion(), scope);
    }

    /**
     * Registers all options on a card ahead of callback arrival and checks lookup support.
     */
    public void registerCard(EscalationOptionCard card) {
        if (card == null || card.getCardId() == null) {
            return;
        }
        List<EscalationOptionCard.EscalationOption> options = card.getOptions();
        if (options == null) {
            return;
        }
        for (EscalationOptionCard.EscalationOption option : options) {
            if (option != null && option.getOptionId() != null) {
                encodeForCard(card, option);
            }
        }
    }

    public CardOptionBinding decode(String payload) {
        String trimmed = ChannelHttpSupport.trimToNull(payload);
        if (trimmed == null) {
            return null;
        }
        if (trimmed.startsWith(INDEXED_PREFIX)) {
            return tokenToBinding.get(trimmed);
        }
        if (trimmed.startsWith(VERSIONED_PREFIX)) {
            String rest = trimmed.substring(VERSIONED_PREFIX.length());
            String[] parts = rest.split("\\|", -1);
            if (parts.length == 5 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
                long ver = 0L;
                try {
                    ver = Long.parseLong(parts[3]);
                } catch (NumberFormatException ignored) {
                }
                return new CardOptionBinding(
                        parts[0],
                        parts[1],
                        ChannelHttpSupport.trimToNull(parts[2]),
                        Math.max(0L, ver),
                        OverrideScope.parse(parts[4])
                );
            }
            return null;
        }
        if (trimmed.startsWith(DIRECT_PREFIX)) {
            String rest = trimmed.substring(DIRECT_PREFIX.length());
            int sep = rest.indexOf('|');
            if (sep > 0 && sep < rest.length() - 1) {
                return new CardOptionBinding(
                        rest.substring(0, sep),
                        rest.substring(sep + 1),
                        null,
                        0L,
                        OverrideScope.STANDARD
                );
            }
        }
        return null;
    }

    /**
     * Produces localized stale-card invalidation feedback when a callback targets an already-resolved escalation.
     */
    public static String formatStaleCardFeedback(String resolvedChannel,
                                                 String resolvedBy,
                                                 String resolutionAction,
                                                 Locale locale) {
        boolean english = locale != null && Locale.ENGLISH.getLanguage().equalsIgnoreCase(locale.getLanguage());
        if (english) {
            String channelName = CrossChannelEscalationCoordinator.channelLabelEn(resolvedChannel);
            String base = "Already resolved via " + channelName + "; this card is invalidated";
            return ChannelHttpSupport.trimToNull(resolvedBy) == null
                    ? base
                    : base + " (by " + resolvedBy.trim() + ")";
        }
        String channelName = CrossChannelEscalationCoordinator.channelLabelZh(resolvedChannel);
        String base = "已由" + channelName + "处理，当前卡片已失效";
        return ChannelHttpSupport.trimToNull(resolvedBy) == null
                ? base
                : base + "（处理人：" + resolvedBy.trim() + "）";
    }

    public static String resolveStaleFeedback(ChannelGateway.EscalationCallbackResult result,
                                              String fallbackChannel,
                                              Locale locale) {
        if (result == null) {
            return formatStaleCardFeedback(fallbackChannel, null, null, locale);
        }
        boolean english = locale != null && Locale.ENGLISH.getLanguage().equalsIgnoreCase(locale.getLanguage());
        String localized = english
                ? ChannelHttpSupport.trimToNull(result.getLocalizedMessageEn())
                : ChannelHttpSupport.trimToNull(result.getLocalizedMessageZh());
        if (localized != null) {
            return localized;
        }
        if (result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE
                || result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.CONFLICT_STALE_VERSION) {
            String channel = ChannelHttpSupport.trimToNull(result.getResolvedChannel());
            if (channel == null) {
                channel = ChannelHttpSupport.trimToNull(fallbackChannel);
            }
            if (channel == null) {
                return english
                        ? "Already resolved on another channel; this card is invalidated"
                        : "已由其他通道处理，当前卡片已失效";
            }
            return formatStaleCardFeedback(channel, result.getResolvedBy(), result.getSelectedOptionId(), locale);
        }
        return ChannelHttpSupport.trimToNull(result.getReason());
    }

    public static boolean isStaleOrConflict(ChannelGateway.EscalationCallbackResult result) {
        if (result == null) {
            return false;
        }
        return result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE
                || result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.CONFLICT_STALE_VERSION;
    }

    public static String resolveConflictErrorCode(ChannelGateway.EscalationCallbackResult result) {
        if (result != null && ChannelHttpSupport.trimToNull(result.getErrorCode()) != null) {
            return result.getErrorCode();
        }
        if (result != null && result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.CONFLICT_STALE_VERSION) {
            return CrossChannelEscalationCoordinator.ERROR_VERSION_CONFLICT;
        }
        return CrossChannelEscalationCoordinator.ERROR_ALREADY_RESOLVED;
    }

    private String encodeIndexed(CardOptionBinding binding) {
        String compositeKey = binding.getCardId() + "\n" + binding.getOptionId() + "\n"
                + (binding.getEscalationId() == null ? "" : binding.getEscalationId()) + "\n"
                + binding.getExpectedVersion() + "\n" + binding.getOverrideScope().name();
        String existing = bindingKeyToToken.get(compositeKey);
        if (existing != null) {
            return existing;
        }
        long id = sequence.incrementAndGet();
        String compact = INDEXED_PREFIX + Long.toString(id, 36);
        if (utf8Length(compact) > maxBytes) {
            throw new IllegalStateException("Compact callback token exceeds maxBytes=" + maxBytes);
        }
        tokenToBinding.put(compact, binding);
        String race = bindingKeyToToken.putIfAbsent(compositeKey, compact);
        if (race != null) {
            tokenToBinding.remove(compact);
            return race;
        }
        return compact;
    }

    public int getMaxBytes() {
        return maxBytes;
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    public static final class CardOptionBinding {
        private final String cardId;
        private final String optionId;
        private final String escalationId;
        private final long expectedVersion;
        private final OverrideScope overrideScope;

        public CardOptionBinding(String cardId, String optionId) {
            this(cardId, optionId, null, 0L, OverrideScope.STANDARD);
        }

        public CardOptionBinding(String cardId,
                                 String optionId,
                                 String escalationId,
                                 long expectedVersion,
                                 OverrideScope overrideScope) {
            this.cardId = cardId;
            this.optionId = optionId;
            this.escalationId = escalationId;
            this.expectedVersion = Math.max(0L, expectedVersion);
            this.overrideScope = overrideScope == null ? OverrideScope.STANDARD : overrideScope;
        }

        public String getCardId() {
            return cardId;
        }

        public String getOptionId() {
            return optionId;
        }

        public String getEscalationId() {
            return escalationId;
        }

        public long getExpectedVersion() {
            return expectedVersion;
        }

        public OverrideScope getOverrideScope() {
            return overrideScope;
        }
    }
}
