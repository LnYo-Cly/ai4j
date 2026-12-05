package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Encodes and decodes escalation button callback tokens within strict platform byte limits
 * (such as Telegram's 64-byte {@code callback_data} limit).
 */
public final class CardCallbackCodec {

    public static final int DEFAULT_MAX_BYTES = 64;
    private static final String DIRECT_PREFIX = "c:";
    private static final String INDEXED_PREFIX = "k:";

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
        if (!safeCard.contains("|") && utf8Length(direct) <= maxBytes) {
            return direct;
        }
        String compositeKey = safeCard + "\n" + safeOption;
        String existing = bindingKeyToToken.get(compositeKey);
        if (existing != null) {
            return existing;
        }
        long id = sequence.incrementAndGet();
        String compact = INDEXED_PREFIX + Long.toString(id, 36);
        if (utf8Length(compact) > maxBytes) {
            throw new IllegalStateException("Compact callback token exceeds maxBytes=" + maxBytes);
        }
        CardOptionBinding binding = new CardOptionBinding(safeCard, safeOption);
        tokenToBinding.put(compact, binding);
        String race = bindingKeyToToken.putIfAbsent(compositeKey, compact);
        if (race != null) {
            tokenToBinding.remove(compact);
            return race;
        }
        return compact;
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
                encode(card.getCardId(), option.getOptionId());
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
        if (trimmed.startsWith(DIRECT_PREFIX)) {
            String rest = trimmed.substring(DIRECT_PREFIX.length());
            int sep = rest.indexOf('|');
            if (sep > 0 && sep < rest.length() - 1) {
                return new CardOptionBinding(rest.substring(0, sep), rest.substring(sep + 1));
            }
        }
        return null;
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

        public CardOptionBinding(String cardId, String optionId) {
            this.cardId = cardId;
            this.optionId = optionId;
        }

        public String getCardId() {
            return cardId;
        }

        public String getOptionId() {
            return optionId;
        }
    }
}
