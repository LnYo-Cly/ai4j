package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes persisted {@code USER_MESSAGE} payloads and legacy {@code <attachments>} blocks
 * back into clean user text plus structured attachment blocks during session replay.
 */
final class AttachmentReplayHelper {

    private static final Pattern ATTACHMENTS_BLOCK_PATTERN = Pattern.compile(
            "(?is)<attachments\\b[^>]*>([\\s\\S]*?)</attachments>"
    );
    private static final Pattern ATTACHMENT_LINE_PATTERN = Pattern.compile(
            "^\\s*-\\s*\\[([A-Za-z0-9_-]+)\\]\\s+(.+)$"
    );
    private static final Pattern ATTR_KEY_PATTERN = Pattern.compile(
            "\\b(name|mimeType|localPath|savedPath|path|url)="
    );

    private AttachmentReplayHelper() {
    }

    static ParsedUserMessage extractFromEventPayload(String rawText, Object rawAttachmentsObj) {
        String text = rawText == null ? "" : rawText;
        List<Map<String, Object>> attachments = new ArrayList<Map<String, Object>>();

        if (rawAttachmentsObj instanceof List) {
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) rawAttachmentsObj;
            for (Object item : list) {
                if (item instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) item;
                    attachments.add(sanitizeForPersistence(map));
                }
            }
        }

        if (text.contains("<attachments") || text.contains("<ATTACHMENTS")) {
            Matcher blockMatcher = ATTACHMENTS_BLOCK_PATTERN.matcher(text);
            StringBuffer cleaned = new StringBuffer();
            while (blockMatcher.find()) {
                String inner = blockMatcher.group(1);
                if (inner != null) {
                    String[] lines = inner.split("\\r?\\n");
                    for (String line : lines) {
                        Matcher lineMatcher = ATTACHMENT_LINE_PATTERN.matcher(line);
                        if (!lineMatcher.matches()) {
                            continue;
                        }
                        Map<String, Object> parsed = parseLine(lineMatcher.group(1), lineMatcher.group(2));
                        if (!containsSameAttachment(attachments, parsed)) {
                            attachments.add(parsed);
                        }
                    }
                }
                blockMatcher.appendReplacement(cleaned, "");
            }
            blockMatcher.appendTail(cleaned);
            text = cleaned.toString().trim();
        }

        return new ParsedUserMessage(text, attachments);
    }

    static List<Map<String, Object>> sanitizeListForPersistence(List<Map<String, Object>> attachments) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (attachments == null || attachments.isEmpty()) {
            return out;
        }
        for (Map<String, Object> att : attachments) {
            if (att != null) {
                out.add(sanitizeForPersistence(att));
            }
        }
        return out;
    }

    static Map<String, Object> sanitizeForPersistence(Map<String, Object> att) {
        Map<String, Object> clean = new LinkedHashMap<String, Object>();
        if (att == null) {
            return clean;
        }
        Object type = att.get("type");
        clean.put("type", type == null ? "DOCUMENT" : String.valueOf(type).trim().toUpperCase(Locale.ROOT));
        putIfNonBlank(clean, "name", att.get("name"));
        putIfNonBlank(clean, "mimeType", att.get("mimeType"));
        String savedPath = firstNonBlank(att.get("savedPath"), att.get("localPath"), att.get("path"));
        if (savedPath != null) {
            clean.put("savedPath", savedPath);
            clean.put("path", savedPath);
        }
        String url = firstNonBlank(att.get("url"), att.get("dataUrl"));
        if (url != null && !url.startsWith("data:") && !url.startsWith("[inline data omitted")) {
            clean.put("url", url);
        }
        return clean;
    }

    private static Map<String, Object> parseLine(String rawType, String rest) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        String type = rawType == null ? "DOCUMENT" : rawType.trim().toUpperCase(Locale.ROOT);
        out.put("type", type);

        Matcher m = ATTR_KEY_PATTERN.matcher(rest);
        List<String> keys = new ArrayList<String>();
        List<Integer> matchStarts = new ArrayList<Integer>();
        List<Integer> valueStarts = new ArrayList<Integer>();
        while (m.find()) {
            keys.add(m.group(1));
            matchStarts.add(Integer.valueOf(m.start()));
            valueStarts.add(Integer.valueOf(m.end()));
        }
        for (int i = 0; i < keys.size(); i++) {
            int end = (i + 1 < keys.size()) ? matchStarts.get(i + 1).intValue() : rest.length();
            String val = rest.substring(valueStarts.get(i).intValue(), end).trim();
            if (val.isEmpty()) {
                continue;
            }
            String key = keys.get(i);
            if ("localPath".equals(key) || "savedPath".equals(key) || "path".equals(key)) {
                out.put("savedPath", val);
                out.put("path", val);
            } else if ("url".equals(key)) {
                if (!val.startsWith("data:")) {
                    out.put("url", val);
                }
            } else {
                out.put(key, val);
            }
        }
        return out;
    }

    private static boolean containsSameAttachment(List<Map<String, Object>> list, Map<String, Object> candidate) {
        String candPath = firstNonBlank(candidate.get("savedPath"), candidate.get("path"));
        String candName = firstNonBlank(candidate.get("name"));
        for (Map<String, Object> existing : list) {
            String exPath = firstNonBlank(existing.get("savedPath"), existing.get("path"));
            if (candPath != null && candPath.equals(exPath)) {
                return true;
            }
            if (candPath == null && exPath == null && candName != null && candName.equals(firstNonBlank(existing.get("name")))) {
                return true;
            }
        }
        return false;
    }

    private static void putIfNonBlank(Map<String, Object> target, String key, Object val) {
        String s = firstNonBlank(val);
        if (s != null) {
            target.put(key, s);
        }
    }

    private static String firstNonBlank(Object... vals) {
        if (vals == null) {
            return null;
        }
        for (Object v : vals) {
            if (v == null) {
                continue;
            }
            String s = String.valueOf(v).trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    static List<Map<String, Object>> buildUserReplayBlocks(ParsedUserMessage parsed) {
        List<Map<String, Object>> blocks = new ArrayList<Map<String, Object>>();
        if (parsed != null && !parsed.cleanText.isEmpty()) {
            Map<String, Object> tb = new LinkedHashMap<String, Object>();
            tb.put("type", "TEXT");
            tb.put("text", parsed.cleanText);
            blocks.add(tb);
        }
        if (parsed != null && parsed.attachments != null) {
            blocks.addAll(parsed.attachments);
        }
        return blocks;
    }

    static final class ParsedUserMessage {
        final String cleanText;
        final List<Map<String, Object>> attachments;

        ParsedUserMessage(String cleanText, List<Map<String, Object>> attachments) {
            this.cleanText = cleanText == null ? "" : cleanText;
            this.attachments = attachments;
        }
    }
}
