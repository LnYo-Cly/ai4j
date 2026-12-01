package io.github.lnyocly.ai4j.cli.rpc;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Zero-dependency Java 8 document preview extractor for Office and structured workspace artifacts
 * ({@code .pptx}, {@code .docx}, {@code .xlsx}, {@code .csv}, {@code .md}, {@code .txt}).
 *
 * <p>Uses standard JDK {@link ZipFile} + XXE-hardened DOM parsing so Desktop Right DockKit
 * can render real slide decks, documents, and spreadsheets without external native binaries.
 */
final class OfficeDocumentPreviewer {

    private static final Pattern SLIDE_PATH_PATTERN = Pattern.compile("^ppt/slides/slide(\\d+)\\.xml$");
    private static final Pattern SHEET_PATH_PATTERN = Pattern.compile("^xl/worksheets/sheet(\\d+)\\.xml$");
    private static final int MAX_PREVIEW_ROWS = 200;
    private static final int MAX_PREVIEW_SLIDES = 80;

    private OfficeDocumentPreviewer() {
    }

    static Map<String, Object> preview(Path file, String displayPath) throws IOException {
        Path nameObj = file.getFileName();
        String fileName = nameObj == null ? "file" : nameObj.toString();
        String ext = TuiHostTools.extractFileExtension(fileName);
        long size = Files.size(file);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", displayPath == null ? fileName : displayPath);
        out.put("name", fileName);
        out.put("extension", ext);
        out.put("sizeBytes", Long.valueOf(size));

        if ("pptx".equals(ext)) {
            out.put("kind", "pptx");
            out.put("slides", extractPptxSlides(file));
            return out;
        }
        if ("docx".equals(ext)) {
            out.put("kind", "docx");
            out.put("blocks", extractDocxBlocks(file));
            return out;
        }
        if ("xlsx".equals(ext)) {
            out.put("kind", "xlsx");
            out.put("sheets", extractXlsxSheets(file));
            return out;
        }
        if ("csv".equals(ext) || "tsv".equals(ext)) {
            out.put("kind", "csv");
            out.put("sheets", Collections.singletonList(extractCsvSheet(file, fileName, "tsv".equals(ext) ? '\t' : ',')));
            return out;
        }
        if ("pdf".equals(ext)) {
            out.put("kind", "pdf");
            return out;
        }
        if ("png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext)
                || "webp".equals(ext) || "gif".equals(ext) || "svg".equals(ext)) {
            out.put("kind", "image");
            return out;
        }
        if ("html".equals(ext) || "htm".equals(ext)) {
            out.put("kind", "html");
            return out;
        }
        // Fallback: text / markdown / code
        byte[] raw = Files.readAllBytes(file);
        int limit = Math.min(raw.length, 256 * 1024);
        String text = new String(raw, 0, limit, StandardCharsets.UTF_8);
        out.put("kind", ("md".equals(ext) || "markdown".equals(ext)) ? "markdown" : "text");
        out.put("content", text);
        out.put("truncated", Boolean.valueOf(raw.length > limit));
        return out;
    }

    static List<Map<String, Object>> extractPptxSlides(Path file) throws IOException {
        List<Map<String, Object>> slides = new ArrayList<Map<String, Object>>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            List<SlideEntry> entries = new ArrayList<SlideEntry>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                Matcher m = SLIDE_PATH_PATTERN.matcher(ze.getName());
                if (m.matches()) {
                    entries.add(new SlideEntry(Integer.parseInt(m.group(1)), ze));
                }
            }
            Collections.sort(entries, new Comparator<SlideEntry>() {
                @Override
                public int compare(SlideEntry a, SlideEntry b) {
                    return Integer.compare(a.index, b.index);
                }
            });
            int count = Math.min(entries.size(), MAX_PREVIEW_SLIDES);
            for (int i = 0; i < count; i++) {
                SlideEntry se = entries.get(i);
                Document doc = parseXml(zip.getInputStream(se.entry));
                List<String> paragraphs = new ArrayList<String>();
                if (doc != null) {
                    NodeList pNodes = doc.getElementsByTagNameNS("*", "p");
                    for (int p = 0; p < pNodes.getLength(); p++) {
                        String line = collectTextByLocalName(pNodes.item(p), "t").trim();
                        if (!line.isEmpty()) {
                            paragraphs.add(line);
                        }
                    }
                }
                String title = paragraphs.isEmpty() ? ("Slide " + se.index) : paragraphs.get(0);
                List<String> bullets = paragraphs.size() > 1
                        ? new ArrayList<String>(paragraphs.subList(1, paragraphs.size()))
                        : Collections.<String>emptyList();

                // Optional speaker notes
                String notes = "";
                ZipEntry notesEntry = zip.getEntry("ppt/notesSlides/notesSlide" + se.index + ".xml");
                if (notesEntry != null) {
                    Document notesDoc = parseXml(zip.getInputStream(notesEntry));
                    if (notesDoc != null) {
                        notes = collectTextByLocalName(notesDoc.getDocumentElement(), "t").trim();
                    }
                }

                Map<String, Object> slide = new LinkedHashMap<String, Object>();
                slide.put("index", Integer.valueOf(se.index));
                slide.put("title", title);
                slide.put("bullets", bullets);
                if (!notes.isEmpty()) {
                    slide.put("notes", notes);
                }
                slides.add(slide);
            }
        }
        return slides;
    }

    static List<Map<String, Object>> extractDocxBlocks(Path file) throws IOException {
        List<Map<String, Object>> blocks = new ArrayList<Map<String, Object>>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry("word/document.xml");
            if (entry == null) {
                return blocks;
            }
            Document doc = parseXml(zip.getInputStream(entry));
            if (doc == null) {
                return blocks;
            }
            NodeList bodyList = doc.getElementsByTagNameNS("*", "body");
            if (bodyList.getLength() == 0) {
                return blocks;
            }
            Node body = bodyList.item(0);
            NodeList children = body.getChildNodes();
            for (int i = 0; i < children.getLength() && blocks.size() < 400; i++) {
                Node child = children.item(i);
                if (!(child instanceof Element)) {
                    continue;
                }
                String local = localName(child);
                if ("p".equals(local)) {
                    String text = collectTextByLocalName(child, "t").trim();
                    if (text.isEmpty()) {
                        continue;
                    }
                    String style = extractDocxParagraphStyle((Element) child);
                    Map<String, Object> blk = new LinkedHashMap<String, Object>();
                    blk.put("type", style.toLowerCase(Locale.ROOT).startsWith("heading") ? "heading" : "paragraph");
                    blk.put("text", text);
                    blocks.add(blk);
                } else if ("tbl".equals(local)) {
                    List<List<String>> rows = new ArrayList<List<String>>();
                    NodeList trList = ((Element) child).getElementsByTagNameNS("*", "tr");
                    for (int r = 0; r < trList.getLength() && rows.size() < 60; r++) {
                        Node tr = trList.item(r);
                        if (!(tr instanceof Element)) continue;
                        List<String> cells = new ArrayList<String>();
                        NodeList tcList = ((Element) tr).getElementsByTagNameNS("*", "tc");
                        for (int c = 0; c < tcList.getLength(); c++) {
                            cells.add(collectTextByLocalName(tcList.item(c), "t").trim());
                        }
                        if (!cells.isEmpty()) {
                            rows.add(cells);
                        }
                    }
                    if (!rows.isEmpty()) {
                        Map<String, Object> blk = new LinkedHashMap<String, Object>();
                        blk.put("type", "table");
                        blk.put("rows", rows);
                        blocks.add(blk);
                    }
                }
            }
        }
        return blocks;
    }

    static List<Map<String, Object>> extractXlsxSheets(Path file) throws IOException {
        List<Map<String, Object>> sheets = new ArrayList<Map<String, Object>>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            List<String> sharedStrings = readXlsxSharedStrings(zip);
            List<SlideEntry> sheetEntries = new ArrayList<SlideEntry>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                Matcher m = SHEET_PATH_PATTERN.matcher(ze.getName());
                if (m.matches()) {
                    sheetEntries.add(new SlideEntry(Integer.parseInt(m.group(1)), ze));
                }
            }
            Collections.sort(sheetEntries, new Comparator<SlideEntry>() {
                @Override
                public int compare(SlideEntry a, SlideEntry b) {
                    return Integer.compare(a.index, b.index);
                }
            });
            for (SlideEntry se : sheetEntries) {
                Document doc = parseXml(zip.getInputStream(se.entry));
                List<List<String>> rows = new ArrayList<List<String>>();
                if (doc != null) {
                    NodeList rowNodes = doc.getElementsByTagNameNS("*", "row");
                    for (int r = 0; r < rowNodes.getLength() && rows.size() < MAX_PREVIEW_ROWS; r++) {
                        Node rowNode = rowNodes.item(r);
                        if (!(rowNode instanceof Element)) continue;
                        List<String> cells = new ArrayList<String>();
                        NodeList cellNodes = ((Element) rowNode).getElementsByTagNameNS("*", "c");
                        for (int c = 0; c < cellNodes.getLength(); c++) {
                            Element cell = (Element) cellNodes.item(c);
                            String type = cell.getAttribute("t");
                            String val = collectTextByLocalName(cell, "v").trim();
                            if ("s".equals(type) && !val.isEmpty()) {
                                try {
                                    int idx = Integer.parseInt(val);
                                    if (idx >= 0 && idx < sharedStrings.size()) {
                                        val = sharedStrings.get(idx);
                                    }
                                } catch (NumberFormatException ignored) {
                                }
                            } else if ("inlineStr".equals(type)) {
                                val = collectTextByLocalName(cell, "t").trim();
                            }
                            cells.add(val);
                        }
                        if (!cells.isEmpty()) {
                            rows.add(cells);
                        }
                    }
                }
                Map<String, Object> sheet = new LinkedHashMap<String, Object>();
                sheet.put("name", "Sheet " + se.index);
                sheet.put("rows", rows);
                sheets.add(sheet);
            }
        }
        return sheets;
    }

    private static List<String> readXlsxSharedStrings(ZipFile zip) throws IOException {
        List<String> list = new ArrayList<String>();
        ZipEntry ss = zip.getEntry("xl/sharedStrings.xml");
        if (ss == null) {
            return list;
        }
        Document doc = parseXml(zip.getInputStream(ss));
        if (doc == null) {
            return list;
        }
        NodeList siNodes = doc.getElementsByTagNameNS("*", "si");
        for (int i = 0; i < siNodes.getLength(); i++) {
            list.add(collectTextByLocalName(siNodes.item(i), "t"));
        }
        return list;
    }

    private static Map<String, Object> extractCsvSheet(Path file, String name, char delimiter) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<List<String>> rows = new ArrayList<List<String>>();
        for (int i = 0; i < lines.size() && rows.size() < MAX_PREVIEW_ROWS; i++) {
            rows.add(parseCsvLine(lines.get(i), delimiter));
        }
        Map<String, Object> sheet = new LinkedHashMap<String, Object>();
        sheet.put("name", name);
        sheet.put("rows", rows);
        return sheet;
    }

    private static List<String> parseCsvLine(String line, char delimiter) {
        List<String> cells = new ArrayList<String>();
        if (line == null) {
            return cells;
        }
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == delimiter && !inQuotes) {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        cells.add(cur.toString().trim());
        return cells;
    }

    private static String extractDocxParagraphStyle(Element pEl) {
        NodeList styles = pEl.getElementsByTagNameNS("*", "pStyle");
        if (styles.getLength() > 0 && styles.item(0) instanceof Element) {
            Element st = (Element) styles.item(0);
            String val = st.getAttribute("w:val");
            if (val == null || val.isEmpty()) {
                val = st.getAttribute("val");
            }
            return val == null ? "" : val;
        }
        return "";
    }

    private static Document parseXml(InputStream is) {
        if (is == null) {
            return null;
        }
        try (InputStream in = is) {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            try {
                dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            } catch (ParserConfigurationException ignored) {
            }
            DocumentBuilder builder = dbf.newDocumentBuilder();
            return builder.parse(in);
        } catch (ParserConfigurationException | SAXException | IOException ex) {
            return null;
        }
    }

    private static String collectTextByLocalName(Node node, String targetLocalName) {
        if (node == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        collectTextRecursive(node, targetLocalName, sb);
        return sb.toString();
    }

    private static void collectTextRecursive(Node node, String targetLocalName, StringBuilder sb) {
        if (node instanceof Element && targetLocalName.equals(localName(node))) {
            String t = node.getTextContent();
            if (t != null) {
                sb.append(t);
            }
            return;
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            collectTextRecursive(children.item(i), targetLocalName, sb);
        }
    }

    private static String localName(Node node) {
        String ln = node.getLocalName();
        if (ln != null && !ln.isEmpty()) {
            return ln;
        }
        String name = node.getNodeName();
        if (name == null) {
            return "";
        }
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static final class SlideEntry {
        final int index;
        final ZipEntry entry;

        SlideEntry(int index, ZipEntry entry) {
            this.index = index;
            this.entry = entry;
        }
    }
}
