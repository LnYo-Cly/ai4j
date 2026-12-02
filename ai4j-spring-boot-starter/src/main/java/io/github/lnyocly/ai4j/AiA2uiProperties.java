package io.github.lnyocly.ai4j;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for optional A2UI 1.0 auto-configuration ({@code ai.a2ui.*}).
 */
@ConfigurationProperties(prefix = "ai.a2ui")
public class AiA2uiProperties {

    private boolean enabled = true;
    private boolean studioCatalogEnabled = true;
    private int maxComponents = 200;
    private int maxDataDepth = 12;
    private Web web = new Web();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isStudioCatalogEnabled() {
        return studioCatalogEnabled;
    }

    public void setStudioCatalogEnabled(boolean studioCatalogEnabled) {
        this.studioCatalogEnabled = studioCatalogEnabled;
    }

    public int getMaxComponents() {
        return maxComponents;
    }

    public void setMaxComponents(int maxComponents) {
        this.maxComponents = maxComponents;
    }

    public int getMaxDataDepth() {
        return maxDataDepth;
    }

    public void setMaxDataDepth(int maxDataDepth) {
        this.maxDataDepth = maxDataDepth;
    }

    public Web getWeb() {
        return web;
    }

    public void setWeb(Web web) {
        this.web = web == null ? new Web() : web;
    }

    public static class Web {
        private boolean enabled = false;
        private String basePath = "/ai/a2ui";
        private int maxSessions = 1024;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBasePath() {
            return basePath;
        }

        public void setBasePath(String basePath) {
            this.basePath = basePath;
        }

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int maxSessions) {
            this.maxSessions = maxSessions;
        }
    }
}
