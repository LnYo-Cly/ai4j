package io.github.lnyocly.ai4j.harness.hub;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties ({@code ai4j.harness.hub.*}) for the standalone
 * {@code ai4j-harness-hub} pure-center control plane.
 */
@ConfigurationProperties(prefix = "ai4j.harness.hub")
public class HarnessHubProperties {

    /** Root directory for default single-file H2 storage and local blobs. */
    private String dataDir = "";

    /** Dual-mode database configuration (empty URL selects local single-file H2). */
    private Db db = new Db();

    /** Local single-owner authentication fallback for zero-config Scenario 2 startups. */
    private Auth auth = new Auth();

    /** Built-in same-origin Web GUI hosting configuration ({@code --no-ui} sets enabled=false). */
    private Ui ui = new Ui();

    /** Scenario 4 strictly opt-in public read-only board configuration (default disabled). */
    private PublicBoard publicBoard = new PublicBoard();

    /** Property-driven H2 -> PostgreSQL migration trigger settings. */
    private Migrate migrate = new Migrate();

    /** Hub-level blob store configuration (defaults to {@code <data-dir>/blobs} local store or S3 when configured). */
    private Blob blob = new Blob();

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public Db getDb() {
        return db;
    }

    public void setDb(Db db) {
        this.db = db == null ? new Db() : db;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth == null ? new Auth() : auth;
    }

    public Ui getUi() {
        return ui;
    }

    public void setUi(Ui ui) {
        this.ui = ui == null ? new Ui() : ui;
    }

    public PublicBoard getPublicBoard() {
        return publicBoard;
    }

    public void setPublicBoard(PublicBoard publicBoard) {
        this.publicBoard = publicBoard == null ? new PublicBoard() : publicBoard;
    }

    public Migrate getMigrate() {
        return migrate;
    }

    public void setMigrate(Migrate migrate) {
        this.migrate = migrate == null ? new Migrate() : migrate;
    }

    public Blob getBlob() {
        return blob;
    }

    public void setBlob(Blob blob) {
        this.blob = blob == null ? new Blob() : blob;
    }

    public static class Blob {
        private boolean enabled = true;
        private String type = "";
        private String localDir = "";
        private String endpoint = "";
        private String bucket = "";
        private String region = "";
        private String accessKey = "";
        private String secretKey = "";
        private String sessionToken = "";
        private String keyPrefix = "";
        private Boolean pathStyleAccess;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getLocalDir() {
            return localDir;
        }

        public void setLocalDir(String localDir) {
            this.localDir = localDir;
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public String getAccessKey() {
            return accessKey;
        }

        public void setAccessKey(String accessKey) {
            this.accessKey = accessKey;
        }

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        public String getSessionToken() {
            return sessionToken;
        }

        public void setSessionToken(String sessionToken) {
            this.sessionToken = sessionToken;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }

        public Boolean getPathStyleAccess() {
            return pathStyleAccess;
        }

        public void setPathStyleAccess(Boolean pathStyleAccess) {
            this.pathStyleAccess = pathStyleAccess;
        }
    }

    public static class Db {
        private String url = "";
        private String username = "";
        private String password = "";
        private int maxPoolSize = 16;
        private int minIdle = 2;
        private long connectionTimeoutMs = 10_000L;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public int getMaxPoolSize() {
            return maxPoolSize;
        }

        public void setMaxPoolSize(int maxPoolSize) {
            this.maxPoolSize = maxPoolSize;
        }

        public int getMinIdle() {
            return minIdle;
        }

        public void setMinIdle(int minIdle) {
            this.minIdle = minIdle;
        }

        public long getConnectionTimeoutMs() {
            return connectionTimeoutMs;
        }

        public void setConnectionTimeoutMs(long connectionTimeoutMs) {
            this.connectionTimeoutMs = connectionTimeoutMs;
        }
    }

    public static class Auth {
        private boolean localEnabled = true;
        private String staticToken = "";
        private String ownerPrincipalId = "local-owner";
        private String ownerDisplayName = "Local Owner";

        public boolean isLocalEnabled() {
            return localEnabled;
        }

        public void setLocalEnabled(boolean localEnabled) {
            this.localEnabled = localEnabled;
        }

        public String getStaticToken() {
            return staticToken;
        }

        public void setStaticToken(String staticToken) {
            this.staticToken = staticToken;
        }

        public String getOwnerPrincipalId() {
            return ownerPrincipalId;
        }

        public void setOwnerPrincipalId(String ownerPrincipalId) {
            this.ownerPrincipalId = ownerPrincipalId;
        }

        public String getOwnerDisplayName() {
            return ownerDisplayName;
        }

        public void setOwnerDisplayName(String ownerDisplayName) {
            this.ownerDisplayName = ownerDisplayName;
        }
    }

    public static class Ui {
        private boolean enabled = true;
        private String staticDir = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getStaticDir() {
            return staticDir;
        }

        public void setStaticDir(String staticDir) {
            this.staticDir = staticDir;
        }
    }

    public static class PublicBoard {
        private boolean enabled = false;
        private String tenantId = "default";
        private String title = "AI4J Harness Public Board";
        private int maxItems = 100;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public int getMaxItems() {
            return maxItems;
        }

        public void setMaxItems(int maxItems) {
            this.maxItems = maxItems;
        }
    }

    public static class Migrate {
        private boolean enabled = false;
        private String fromH2 = "";
        private String toPg = "";
        private String h2User = "sa";
        private String h2Password = "";
        private String pgUser = "postgres";
        private String pgPassword = "";
        private boolean dryRun = false;
        private boolean autoInitializeTargetSchema = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getFromH2() {
            return fromH2;
        }

        public void setFromH2(String fromH2) {
            this.fromH2 = fromH2;
        }

        public String getToPg() {
            return toPg;
        }

        public void setToPg(String toPg) {
            this.toPg = toPg;
        }

        public String getH2User() {
            return h2User;
        }

        public void setH2User(String h2User) {
            this.h2User = h2User;
        }

        public String getH2Password() {
            return h2Password;
        }

        public void setH2Password(String h2Password) {
            this.h2Password = h2Password;
        }

        public String getPgUser() {
            return pgUser;
        }

        public void setPgUser(String pgUser) {
            this.pgUser = pgUser;
        }

        public String getPgPassword() {
            return pgPassword;
        }

        public void setPgPassword(String pgPassword) {
            this.pgPassword = pgPassword;
        }

        public boolean isDryRun() {
            return dryRun;
        }

        public void setDryRun(boolean dryRun) {
            this.dryRun = dryRun;
        }

        public boolean isAutoInitializeTargetSchema() {
            return autoInitializeTargetSchema;
        }

        public void setAutoInitializeTargetSchema(boolean autoInitializeTargetSchema) {
            this.autoInitializeTargetSchema = autoInitializeTargetSchema;
        }
    }
}
