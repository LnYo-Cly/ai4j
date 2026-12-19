package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reusable completion gate that checks submitted artifacts against an
 * application-declared {@link ArtifactContract}. It verifies, deterministically:
 * expected artifacts exist and parse, required fields are present, no fields
 * outside the declared whitelist appear (which also rejects shadow columns),
 * identifier values occur verbatim in their declared sources, and field values
 * stay inside the declared controlled vocabulary.
 *
 * <p>CSV artifacts are read as a header row plus data rows; JSON artifacts as
 * an object or an array of objects. Anything else fails as unparsable.</p>
 */
public class ArtifactContractGate implements HarnessGate {

    private final String name;
    private final ArtifactContract contract;
    private final ArtifactReader reader;

    public ArtifactContractGate(String name, ArtifactContract contract, ArtifactReader reader) {
        this.name = name == null || name.trim().isEmpty() ? "artifact-contract" : name;
        this.contract = contract;
        this.reader = reader;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public GateResult evaluate(TaskRecord task, SubmissionRecord submission, HarnessState state) {
        if (contract == null || contract.getArtifacts().isEmpty()) {
            return GateResult.pass(name);
        }
        if (reader == null) {
            List<GateViolation> violations = new ArrayList<GateViolation>();
            addViolation(violations, "no ArtifactReader configured", "ARTIFACT_READER_MISSING", name,
                    "ArtifactReader", "null", "configure an ArtifactReader for artifact contract gate");
            return GateResult.fail(name, "no ArtifactReader configured", violations);
        }
        List<String> failures = new ArrayList<String>();
        List<GateViolation> violations = new ArrayList<GateViolation>();
        Map<String, String> sourceText = new LinkedHashMap<String, String>();
        Map<String, ParsedArtifact> sourceParsed = new LinkedHashMap<String, ParsedArtifact>();
        for (ArtifactContract.ArtifactSpec spec : contract.getArtifacts()) {
            checkArtifact(spec, submission, state, sourceText, sourceParsed, failures, violations);
        }
        if (!failures.isEmpty()) {
            StringBuilder reason = new StringBuilder();
            for (String failure : failures) {
                if (reason.length() > 0) {
                    reason.append("; ");
                }
                reason.append(failure);
            }
            return GateResult.fail(name, reason.toString(), violations);
        }
        return GateResult.pass(name);
    }

    private void addViolation(List<GateViolation> violations, String message, String code, String target,
                              String expected, String actual, String remediationHint) {
        violations.add(GateViolation.builder()
                .code(code)
                .target(target)
                .expected(expected)
                .actual(actual)
                .remediationHint(remediationHint)
                .build());
    }

    private void checkArtifact(ArtifactContract.ArtifactSpec spec,
                               SubmissionRecord submission,
                               HarnessState state,
                               Map<String, String> sourceText,
                               Map<String, ParsedArtifact> sourceParsed,
                               List<String> failures,
                               List<GateViolation> violations) {
        String label = spec.getName() == null ? spec.getLocation() : spec.getName();
        String content = resolve(spec, submission, state);
        if (content == null) {
            String message = label + ": artifact not found at " + spec.getLocation();
            failures.add(message);
            addViolation(violations, message, "ARTIFACT_NOT_FOUND", label, spec.getLocation(), "missing",
                    "provide artifact at the declared location");
            return;
        }
        ParsedArtifact parsed = parse(content);
        if (parsed == null) {
            String message = label + ": content is neither csv nor json";
            failures.add(message);
            addViolation(violations, message, "ARTIFACT_UNPARSABLE", label, "csv or json", "unparsable",
                    "emit the artifact as csv or json");
            return;
        }
        Set<String> required = spec.getRequiredFields();
        for (String field : required) {
            if (!parsed.fields.contains(field)) {
                String message = label + ": missing required field '" + field + "'";
                failures.add(message);
                addViolation(violations, message, "MISSING_REQUIRED_FIELD", label + "." + field, field, "missing",
                        "include the required field in the artifact");
            }
        }
        Set<String> allowed = spec.getAllowedFields();
        if (allowed != null) {
            for (String field : parsed.fields) {
                if (!allowed.contains(field)) {
                    String message = label + ": undeclared field '" + field + "'";
                    failures.add(message);
                    addViolation(violations, message, "UNDECLARED_FIELD", label + "." + field,
                            String.valueOf(allowed), field, "remove undeclared fields or extend the contract whitelist");
                }
            }
        }
        for (Map.Entry<String, String> entry : spec.getIdentifierFields().entrySet()) {
            String field = entry.getKey();
            String sourceName = entry.getValue();
            String text = sourceText.get(sourceName);
            if (text == null && !sourceText.containsKey(sourceName)) {
                String location = contract.getSources().get(sourceName);
                text = location == null ? null : reader.read(location);
                sourceText.put(sourceName, text);
            }
            if (text == null) {
                String message = label + ": source '" + sourceName + "' unavailable for field '" + field + "'";
                failures.add(message);
                addViolation(violations, message, "SOURCE_UNAVAILABLE", label + "." + field, sourceName,
                        "unavailable", "provide the declared source for identifier verification");
                continue;
            }
            for (String value : parsed.columnValues(field)) {
                if (!value.isEmpty() && !text.contains(value)) {
                    String message = label + ": identifier '" + value + "' in field '" + field
                            + "' not found verbatim in source '" + sourceName + "'";
                    failures.add(message);
                    addViolation(violations, message, "IDENTIFIER_NOT_IN_SOURCE", label + "." + field,
                            "verbatim match in source '" + sourceName + "'", value,
                            "use an identifier present verbatim in the declared source");
                }
            }
        }
        for (Map.Entry<String, String[]> entry : spec.getCoverageFields().entrySet()) {
            String field = entry.getKey();
            String sourceName = entry.getValue()[0];
            String sourceField = entry.getValue()[1];
            ParsedArtifact source = sourceParsed.get(sourceName);
            if (source == null && !sourceParsed.containsKey(sourceName)) {
                String text = sourceText.get(sourceName);
                if (text == null && !sourceText.containsKey(sourceName)) {
                    String location = contract.getSources().get(sourceName);
                    text = location == null ? null : reader.read(location);
                    sourceText.put(sourceName, text);
                }
                source = text == null ? null : parse(text);
                sourceParsed.put(sourceName, source);
            }
            if (source == null) {
                String message = label + ": source '" + sourceName
                        + "' unavailable or unparsable for coverage of field '" + field + "'";
                failures.add(message);
                addViolation(violations, message, "COVERAGE_SOURCE_UNAVAILABLE", label + "." + field, sourceName,
                        "unavailable or unparsable", "provide a parsable source for coverage verification");
                continue;
            }
            Set<String> present = parsed.columnValues(field);
            for (String expected : source.columnValues(sourceField)) {
                if (!expected.isEmpty() && !present.contains(expected)) {
                    String message = label + ": missing '" + expected + "' from source '"
                            + sourceName + "' field '" + sourceField + "'";
                    failures.add(message);
                    addViolation(violations, message, "MISSING_COVERAGE_VALUE", label + "." + field,
                            expected, "missing", "cover every value from source '" + sourceName
                                    + "' field '" + sourceField + "'");
                }
            }
        }
        for (Map.Entry<String, Set<String>> entry : spec.getControlledVocabulary().entrySet()) {
            String field = entry.getKey();
            Set<String> terms = entry.getValue();
            for (String value : parsed.columnValues(field)) {
                if (!value.isEmpty() && !terms.contains(value)) {
                    String message = label + ": value '" + value + "' in field '" + field
                            + "' outside declared vocabulary";
                    failures.add(message);
                    addViolation(violations, message, "VOCABULARY_VIOLATION", label + "." + field,
                            String.valueOf(terms), value, "use a value from the declared controlled vocabulary");
                }
            }
        }
    }

    private String resolve(ArtifactContract.ArtifactSpec spec,
                           SubmissionRecord submission,
                           HarnessState state) {
        String declared = spec.getLocation();
        List<String> candidates = new ArrayList<String>();
        candidates.add(declared);
        if (submission != null && submission.getDeliverables() != null) {
            for (String deliverable : submission.getDeliverables()) {
                if (matches(deliverable, declared)) {
                    candidates.add(deliverable);
                }
            }
        }
        if (state != null && state.getEvidence() != null) {
            for (EvidenceRecord record : state.getEvidence().values()) {
                String location = record == null ? null : record.getLocation();
                if (matches(location, declared)) {
                    candidates.add(location);
                }
            }
        }
        for (String candidate : candidates) {
            String content = candidate == null ? null : reader.read(candidate);
            if (content != null) {
                return content;
            }
        }
        return null;
    }

    private boolean matches(String candidate, String declared) {
        return candidate != null && declared != null
                && (candidate.equals(declared) || candidate.endsWith("/" + declared)
                || candidate.endsWith("\\" + declared));
    }

    private ParsedArtifact parse(String content) {
        String trimmed = content.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return parseJson(trimmed);
        }
        return parseCsv(content);
    }

    private ParsedArtifact parseJson(String trimmed) {
        Object document;
        try {
            document = HarnessJson.parseAny(trimmed);
        } catch (RuntimeException error) {
            return null;
        }
        ParsedArtifact parsed = new ParsedArtifact();
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        if (document instanceof Map) {
            rows.add(toStringKeyMap((Map<?, ?>) document));
        } else if (document instanceof List) {
            for (Object element : (List<?>) document) {
                if (element instanceof Map) {
                    rows.add(toStringKeyMap((Map<?, ?>) element));
                }
            }
        } else {
            return null;
        }
        for (Map<String, Object> row : rows) {
            parsed.fields.addAll(row.keySet());
            parsed.rows.add(row);
        }
        return parsed;
    }

    private Map<String, Object> toStringKeyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() != null) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return copy;
    }

    private ParsedArtifact parseCsv(String content) {
        String[] lines = content.split("\\r?\\n");
        List<List<String>> records = new ArrayList<List<String>>();
        for (String line : lines) {
            if (!line.trim().isEmpty()) {
                records.add(csvFields(line));
            }
        }
        if (records.isEmpty()) {
            return null;
        }
        List<String> header = records.get(0);
        ParsedArtifact parsed = new ParsedArtifact();
        parsed.fields.addAll(header);
        for (int i = 1; i < records.size(); i++) {
            List<String> values = records.get(i);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            for (int c = 0; c < header.size(); c++) {
                row.put(header.get(c), c < values.size() ? values.get(c) : "");
            }
            parsed.rows.add(row);
        }
        return parsed;
    }

    private List<String> csvFields(String line) {
        List<String> fields = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    current.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private static final class ParsedArtifact {
        private final Set<String> fields = new LinkedHashSet<String>();
        private final List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();

        private Set<String> columnValues(String field) {
            Set<String> values = new LinkedHashSet<String>();
            for (Map<String, Object> row : rows) {
                Object value = row.get(field);
                if (value != null) {
                    values.add(String.valueOf(value).trim());
                }
            }
            return values;
        }
    }
}
