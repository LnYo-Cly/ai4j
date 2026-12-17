package io.github.lnyocly.ai4j.cli.provider;

import java.util.ArrayList;
import java.util.List;

public class CliProviderProfile {

    private String provider;
    private String protocol;
    private String model;
    private String baseUrl;
    private String apiKey;
    private List<String> customModels;
    private List<String> enabledModels;

    public CliProviderProfile() {
    }

    public CliProviderProfile(String provider, String protocol, String model, String baseUrl, String apiKey) {
        this(provider, protocol, model, baseUrl, apiKey, null, null);
    }

    public CliProviderProfile(String provider, String protocol, String model, String baseUrl, String apiKey, List<String> customModels) {
        this(provider, protocol, model, baseUrl, apiKey, customModels, null);
    }

    public CliProviderProfile(String provider, String protocol, String model, String baseUrl, String apiKey, List<String> customModels, List<String> enabledModels) {
        this.provider = provider;
        this.protocol = protocol;
        this.model = model;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.customModels = customModels == null ? null : new ArrayList<String>(customModels);
        this.enabledModels = enabledModels == null ? null : new ArrayList<String>(enabledModels);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .provider(provider)
                .protocol(protocol)
                .model(model)
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .customModels(customModels)
                .enabledModels(enabledModels);
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getProtocol() {
        return protocol;
    }

    public void setProtocol(String protocol) {
        this.protocol = protocol;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public List<String> getCustomModels() {
        return customModels == null ? null : new ArrayList<String>(customModels);
    }

    public void setCustomModels(List<String> customModels) {
        this.customModels = customModels == null ? null : new ArrayList<String>(customModels);
    }

    public List<String> getEnabledModels() {
        return enabledModels == null ? null : new ArrayList<String>(enabledModels);
    }

    public void setEnabledModels(List<String> enabledModels) {
        this.enabledModels = enabledModels == null ? null : new ArrayList<String>(enabledModels);
    }

    public static final class Builder {

        private String provider;
        private String protocol;
        private String model;
        private String baseUrl;
        private String apiKey;
        private List<String> customModels;
        private List<String> enabledModels;

        private Builder() {
        }

        public Builder provider(String provider) {
            this.provider = provider;
            return this;
        }

        public Builder protocol(String protocol) {
            this.protocol = protocol;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        public Builder customModels(List<String> customModels) {
            this.customModels = customModels == null ? null : new ArrayList<String>(customModels);
            return this;
        }

        public Builder enabledModels(List<String> enabledModels) {
            this.enabledModels = enabledModels == null ? null : new ArrayList<String>(enabledModels);
            return this;
        }

        public CliProviderProfile build() {
            return new CliProviderProfile(provider, protocol, model, baseUrl, apiKey, customModels, enabledModels);
        }
    }
}
