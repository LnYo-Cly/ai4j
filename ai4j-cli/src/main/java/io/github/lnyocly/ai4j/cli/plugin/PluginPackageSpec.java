package io.github.lnyocly.ai4j.cli.plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manifest and persisted metadata for a globally installed AI4J plugin under {@code ~/.ai4j/plugins/<id>/}.
 */
public final class PluginPackageSpec {

    private String id;
    private String name;
    private String version;
    private String description;
    private String author;
    private String source;
    private String sourceType;
    private String repository;
    private String ref;
    private String subdir;
    private boolean enabled = true;
    private List<String> capabilities = new ArrayList<String>();
    private String javaSource;
    private String jar;
    private String script;
    private String scriptToolName;
    private String scriptToolDescription;
    private Map<String, Object> scriptSchema = new LinkedHashMap<String, Object>();
    private String tuiSlot;
    private String guiEntry;
    private List<Map<String, Object>> guiSlots = new ArrayList<Map<String, Object>>();
    private List<Map<String, Object>> settingsSchema = new ArrayList<Map<String, Object>>();
    private List<String> skills = new ArrayList<String>();
    private List<String> commands = new ArrayList<String>();
    private String sha256;
    private List<String> permissions = new ArrayList<String>();
    private boolean trustConfirmed = false;
    private String trustTier;
    private long installedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getAuthor() {
        return author;
    }

    public void setAuthor(String author) {
        this.author = author;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getRepository() {
        return repository;
    }

    public void setRepository(String repository) {
        this.repository = repository;
    }

    public String getRef() {
        return ref;
    }

    public void setRef(String ref) {
        this.ref = ref;
    }

    public String getSubdir() {
        return subdir;
    }

    public void setSubdir(String subdir) {
        this.subdir = subdir;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getCapabilities() {
        return capabilities == null ? Collections.<String>emptyList() : capabilities;
    }

    public void setCapabilities(List<String> capabilities) {
        this.capabilities = capabilities == null
                ? new ArrayList<String>()
                : new ArrayList<String>(capabilities);
    }

    public String getJavaSource() {
        return javaSource;
    }

    public void setJavaSource(String javaSource) {
        this.javaSource = javaSource;
    }

    public String getJar() {
        return jar;
    }

    public void setJar(String jar) {
        this.jar = jar;
    }

    public String getScript() {
        return script;
    }

    public void setScript(String script) {
        this.script = script;
    }

    public String getScriptToolName() {
        return scriptToolName;
    }

    public void setScriptToolName(String scriptToolName) {
        this.scriptToolName = scriptToolName;
    }

    public String getScriptToolDescription() {
        return scriptToolDescription;
    }

    public void setScriptToolDescription(String scriptToolDescription) {
        this.scriptToolDescription = scriptToolDescription;
    }

    public Map<String, Object> getScriptSchema() {
        return scriptSchema == null ? Collections.<String, Object>emptyMap() : scriptSchema;
    }

    public void setScriptSchema(Map<String, Object> scriptSchema) {
        this.scriptSchema = scriptSchema == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(scriptSchema);
    }

    public String getTuiSlot() {
        return tuiSlot;
    }

    public void setTuiSlot(String tuiSlot) {
        this.tuiSlot = tuiSlot;
    }

    public String getGuiEntry() {
        return guiEntry;
    }

    public void setGuiEntry(String guiEntry) {
        this.guiEntry = guiEntry;
    }

    public List<Map<String, Object>> getGuiSlots() {
        return guiSlots == null ? Collections.<Map<String, Object>>emptyList() : guiSlots;
    }

    public void setGuiSlots(List<Map<String, Object>> guiSlots) {
        this.guiSlots = guiSlots == null
                ? new ArrayList<Map<String, Object>>()
                : new ArrayList<Map<String, Object>>(guiSlots);
    }

    public List<Map<String, Object>> getSettingsSchema() {
        return settingsSchema == null ? Collections.<Map<String, Object>>emptyList() : settingsSchema;
    }

    public void setSettingsSchema(List<Map<String, Object>> settingsSchema) {
        this.settingsSchema = settingsSchema == null
                ? new ArrayList<Map<String, Object>>()
                : new ArrayList<Map<String, Object>>(settingsSchema);
    }

    public List<String> getSkills() {
        return skills == null ? Collections.<String>emptyList() : skills;
    }

    public void setSkills(List<String> skills) {
        this.skills = skills == null ? new ArrayList<String>() : new ArrayList<String>(skills);
    }

    public List<String> getCommands() {
        return commands == null ? Collections.<String>emptyList() : commands;
    }

    public void setCommands(List<String> commands) {
        this.commands = commands == null ? new ArrayList<String>() : new ArrayList<String>(commands);
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public List<String> getPermissions() {
        return permissions == null ? Collections.<String>emptyList() : permissions;
    }

    public void setPermissions(List<String> permissions) {
        this.permissions = permissions == null
                ? new ArrayList<String>()
                : new ArrayList<String>(permissions);
    }

    public boolean isTrustConfirmed() {
        return trustConfirmed;
    }

    public void setTrustConfirmed(boolean trustConfirmed) {
        this.trustConfirmed = trustConfirmed;
    }

    public String getTrustTier() {
        return trustTier;
    }

    public void setTrustTier(String trustTier) {
        this.trustTier = trustTier;
    }

    public long getInstalledAt() {
        return installedAt;
    }

    public void setInstalledAt(long installedAt) {
        this.installedAt = installedAt;
    }
}
