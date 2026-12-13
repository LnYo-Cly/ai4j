package io.github.lnyocly.ai4j.harness;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Embedded SQLite {@link DataSource} hardened for local canonical Harness storage
 * on Windows, macOS, and Linux (JDK 8 and JDK 21 dual-stack compatible).
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Pins {@code org.sqlite.tmpdir} to {@code ~/.ai4j/native/} (configurable for tests)
 *       before native library extraction so Windows AV/temp locks cannot break loading.</li>
 *   <li>Initializes every database file with {@code PRAGMA journal_mode=WAL} and
 *       {@code PRAGMA auto_vacuum=INCREMENTAL}.</li>
 *   <li>Applies per-connection PRAGMAs on EVERY opened connection:
 *       {@code PRAGMA busy_timeout=5000}, {@code PRAGMA foreign_keys=ON}, and
 *       {@code PRAGMA synchronous=FULL}.</li>
 *   <li>Enforces single-writer serialization ({@link Semaphore}) with
 *       {@code BEGIN IMMEDIATE} for write transactions while opening separate concurrent
 *       read connections ({@code PRAGMA query_only=ON}) so readers and writers never hit
 *       {@code SQLITE_BUSY} lock-upgrade deadlocks.</li>
 *   <li>Exposes {@link #checkpointAndVacuum()} executing
 *       {@code PRAGMA wal_checkpoint(TRUNCATE)} and {@code PRAGMA incremental_vacuum}
 *       for 24/7 long-running storage hygiene.</li>
 * </ul>
 */
public final class SqliteHarnessDataSource implements DataSource, AutoCloseable {

    public static final int DEFAULT_BUSY_TIMEOUT_MILLIS = 5000;
    public static final String SYS_PROP_NATIVE_TMPDIR = "ai4j.sqlite.tmpdir";
    public static final String SQLITE_TMPDIR_PROPERTY = "org.sqlite.tmpdir";

    private static final Pattern SAFE_WORKSPACE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final Object NATIVE_TMPDIR_LOCK = new Object();

    private static final String PRAGMA_JOURNAL_MODE_WAL = "PRAGMA journal_mode=WAL";
    private static final String PRAGMA_AUTO_VACUUM_INCREMENTAL = "PRAGMA auto_vacuum=INCREMENTAL";
    private static final String PRAGMA_BUSY_TIMEOUT_DEFAULT = "PRAGMA busy_timeout=5000";
    private static final String PRAGMA_FOREIGN_KEYS_ON = "PRAGMA foreign_keys=ON";
    private static final String PRAGMA_SYNCHRONOUS_FULL = "PRAGMA synchronous=FULL";
    private static final String PRAGMA_QUERY_ONLY_ON = "PRAGMA query_only=ON";
    private static final String PRAGMA_WAL_CHECKPOINT_TRUNCATE = "PRAGMA wal_checkpoint(TRUNCATE)";
    private static final String PRAGMA_INCREMENTAL_VACUUM = "PRAGMA incremental_vacuum";
    private static final String PRAGMA_QUERY_JOURNAL_MODE = "PRAGMA journal_mode";
    private static final String PRAGMA_QUERY_AUTO_VACUUM = "PRAGMA auto_vacuum";

    private final Path databasePath;
    private final Path nativeTmpDir;
    private final String jdbcUrl;
    private final int busyTimeoutMillis;
    private final boolean readOnlyOnly;
    private final Semaphore writePermit = new Semaphore(1, true);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile PrintWriter logWriter;
    private volatile int loginTimeoutSeconds;

    public SqliteHarnessDataSource(Path databasePath) {
        this(databasePath, null, DEFAULT_BUSY_TIMEOUT_MILLIS, false);
    }

    public SqliteHarnessDataSource(Path databasePath, Path nativeTmpDir) {
        this(databasePath, nativeTmpDir, DEFAULT_BUSY_TIMEOUT_MILLIS, false);
    }

    public SqliteHarnessDataSource(Path databasePath, Path nativeTmpDir, int busyTimeoutMillis) {
        this(databasePath, nativeTmpDir, busyTimeoutMillis, false);
    }

    /**
     * Opens an existing SQLite database file strictly read-only without creating files,
     * creating parent directories, or mutating journal/auto-vacuum PRAGMAs on disk.
     *
     * @throws IllegalArgumentException if {@code databasePath} is null, missing, or not a regular file
     */
    public static SqliteHarnessDataSource openReadOnly(Path databasePath) {
        return openReadOnly(databasePath, null, DEFAULT_BUSY_TIMEOUT_MILLIS);
    }

    /** Opens an existing SQLite database file strictly read-only with an explicit native tmpdir override. */
    public static SqliteHarnessDataSource openReadOnly(Path databasePath, Path nativeTmpDir) {
        return openReadOnly(databasePath, nativeTmpDir, DEFAULT_BUSY_TIMEOUT_MILLIS);
    }

    /** Opens an existing SQLite database file strictly read-only with explicit native tmpdir and busy timeout. */
    public static SqliteHarnessDataSource openReadOnly(Path databasePath, Path nativeTmpDir, int busyTimeoutMillis) {
        return new SqliteHarnessDataSource(databasePath, nativeTmpDir, busyTimeoutMillis, true);
    }

    private SqliteHarnessDataSource(Path databasePath,
                                    Path nativeTmpDir,
                                    int busyTimeoutMillis,
                                    boolean readOnlyOnly) {
        if (databasePath == null) {
            throw new IllegalArgumentException("SQLite database path is required");
        }
        this.databasePath = databasePath.toAbsolutePath().normalize();
        this.nativeTmpDir = resolveNativeTmpDir(nativeTmpDir);
        this.busyTimeoutMillis = busyTimeoutMillis <= 0 ? DEFAULT_BUSY_TIMEOUT_MILLIS : busyTimeoutMillis;
        this.readOnlyOnly = readOnlyOnly;
        this.jdbcUrl = "jdbc:sqlite:" + this.databasePath.toString().replace('\\', '/');

        if (readOnlyOnly) {
            if (!Files.isRegularFile(this.databasePath)) {
                throw new IllegalArgumentException(
                        "SQLite database file does not exist or is not a regular file: " + this.databasePath);
            }
            configureNativeTmpDir(this.nativeTmpDir);
        } else {
            configureNativeTmpDir(this.nativeTmpDir);
            ensureParentDirectory(this.databasePath);
            initializeDatabasePragmas();
        }
    }

    /** Returns the default SQLite native library extraction directory ({@code ~/.ai4j/native}). */
    public static Path defaultNativeTmpDir() {
        String configured = System.getProperty(SYS_PROP_NATIVE_TMPDIR);
        if (configured != null && !configured.trim().isEmpty()) {
            return Paths.get(configured.trim()).toAbsolutePath().normalize();
        }
        String userHome = System.getProperty("user.home");
        if (userHome == null || userHome.trim().isEmpty()) {
            userHome = ".";
        }
        return Paths.get(userHome, ".ai4j", "native").toAbsolutePath().normalize();
    }

    /**
     * Resolves the canonical local SQLite path for a workspace:
     * {@code ~/.ai4j/workspaces/<workspaceId>/harness.db}.
     */
    public static Path defaultDatabasePath(String workspaceId) {
        String cleanId = validateWorkspaceId(workspaceId);
        String userHome = System.getProperty("user.home");
        if (userHome == null || userHome.trim().isEmpty()) {
            userHome = ".";
        }
        return Paths.get(userHome, ".ai4j", "workspaces", cleanId, "harness.db")
                .toAbsolutePath().normalize();
    }

    public Path getDatabasePath() {
        return databasePath;
    }

    public Path getNativeTmpDir() {
        return nativeTmpDir;
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public int getBusyTimeoutMillis() {
        return busyTimeoutMillis;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public boolean isReadOnly() {
        return readOnlyOnly;
    }

    /**
     * Opens a concurrent read connection with all mandatory per-connection PRAGMAs
     * ({@code busy_timeout}, {@code foreign_keys=ON}, {@code synchronous=FULL}, {@code query_only=ON})
     * and {@code DEFERRED} snapshot transactions so readers never block or contend with the single writer.
     */
    public Connection openReadConnection() throws SQLException {
        ensureOpen();
        return openConfiguredConnection(SQLiteConfig.TransactionMode.DEFERRED, true);
    }

    /**
     * Acquires the single-writer lock and opens a serialized writer connection configured
     * for {@code BEGIN IMMEDIATE} transactions and all mandatory per-connection PRAGMAs.
     * Closing the returned {@link Connection} ALWAYS releases the single-writer lock.
     */
    public Connection openWriteConnection() throws SQLException {
        ensureOpen();
        ensureWritable();
        writePermit.acquireUninterruptibly();
        Connection raw = null;
        boolean handedOff = false;
        try {
            ensureOpen();
            raw = openConfiguredConnection(SQLiteConfig.TransactionMode.IMMEDIATE, false);
            Connection wrapped = wrapSerializedWriteConnection(raw);
            handedOff = true;
            return wrapped;
        } finally {
            if (!handedOff) {
                closeQuietly(raw);
                writePermit.release();
            }
        }
    }

    /**
     * Runs 24/7 maintenance hygiene under the single-writer lock:
     * {@code PRAGMA wal_checkpoint(TRUNCATE)} followed by {@code PRAGMA incremental_vacuum}.
     */
    public MaintenanceReport checkpointAndVacuum() {
        ensureOpenUnchecked();
        if (readOnlyOnly) {
            throw new HarnessStoreException("SqliteHarnessDataSource is opened read-only: " + databasePath);
        }
        writePermit.acquireUninterruptibly();
        try (Connection conn = openConfiguredConnection(SQLiteConfig.TransactionMode.IMMEDIATE, false);
             Statement st = conn.createStatement()) {
            int busy = 0;
            int logFrames = 0;
            int checkpointedFrames = 0;
            try (ResultSet rs = st.executeQuery(PRAGMA_WAL_CHECKPOINT_TRUNCATE)) {
                if (rs.next()) {
                    busy = rs.getInt(1);
                    logFrames = rs.getInt(2);
                    checkpointedFrames = rs.getInt(3);
                }
            }
            st.execute(PRAGMA_INCREMENTAL_VACUUM);
            String journalMode = querySingleString(st, PRAGMA_QUERY_JOURNAL_MODE);
            int autoVacuumMode = querySingleInt(st, PRAGMA_QUERY_AUTO_VACUUM);
            return new MaintenanceReport(journalMode, autoVacuumMode, busy, logFrames, checkpointedFrames);
        } catch (SQLException error) {
            throw new HarnessStoreException("SQLite checkpointAndVacuum maintenance failed for " + databasePath, error);
        } finally {
            writePermit.release();
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        ensureOpen();
        if (readOnlyOnly) {
            return openReadConnection();
        }
        return openConfiguredConnection(SQLiteConfig.TransactionMode.IMMEDIATE, false);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }

    @Override
    public void close() {
        closed.set(true);
    }

    @Override
    public PrintWriter getLogWriter() {
        return logWriter;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        this.logWriter = out;
    }

    @Override
    public void setLoginTimeout(int seconds) {
        this.loginTimeoutSeconds = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeoutSeconds;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("SqliteHarnessDataSource does not use java.util.logging");
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface != null && iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("SqliteHarnessDataSource cannot unwrap to " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface != null && iface.isInstance(this);
    }

    private void initializeDatabasePragmas() {
        writePermit.acquireUninterruptibly();
        try (Connection conn = openRawConnection(SQLiteConfig.TransactionMode.IMMEDIATE);
             Statement st = conn.createStatement()) {
            applyBusyTimeout(conn, st);
            st.execute(PRAGMA_FOREIGN_KEYS_ON);
            st.execute(PRAGMA_AUTO_VACUUM_INCREMENTAL);
            String mode = querySingleString(st, PRAGMA_JOURNAL_MODE_WAL);
            if (mode != null && !"wal".equals(mode.toLowerCase(Locale.ROOT))) {
                throw new HarnessStoreException("SQLite failed to enable WAL mode for " + databasePath
                        + " (actual mode: " + mode + ")");
            }
            st.execute(PRAGMA_SYNCHRONOUS_FULL);
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize SQLite Harness database: " + databasePath, error);
        } finally {
            writePermit.release();
        }
    }

    private Connection openConfiguredConnection(SQLiteConfig.TransactionMode txMode,
                                                boolean readOnly) throws SQLException {
        boolean sqlReadOnly = readOnly && readOnlyOnly;
        Connection conn = openRawConnection(txMode, sqlReadOnly);
        boolean ok = false;
        try (Statement st = conn.createStatement()) {
            applyBusyTimeout(conn, st);
            st.execute(PRAGMA_FOREIGN_KEYS_ON);
            if (!sqlReadOnly) {
                st.execute(PRAGMA_SYNCHRONOUS_FULL);
            }
            if (readOnly) {
                st.execute(PRAGMA_QUERY_ONLY_ON);
            }
            ok = true;
            return conn;
        } finally {
            if (!ok) {
                closeQuietly(conn);
            }
        }
    }

    private Connection openRawConnection(SQLiteConfig.TransactionMode txMode) throws SQLException {
        return openRawConnection(txMode, false);
    }

    private Connection openRawConnection(SQLiteConfig.TransactionMode txMode,
                                         boolean sqlReadOnly) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(busyTimeoutMillis);
        config.enforceForeignKeys(true);
        if (sqlReadOnly) {
            config.setReadOnly(true);
        } else {
            config.setSynchronous(SQLiteConfig.SynchronousMode.FULL);
        }
        config.setTransactionMode(txMode);
        return config.createConnection(jdbcUrl);
    }

    private void applyBusyTimeout(Connection conn, Statement st) throws SQLException {
        if (busyTimeoutMillis == DEFAULT_BUSY_TIMEOUT_MILLIS) {
            st.execute(PRAGMA_BUSY_TIMEOUT_DEFAULT);
        } else if (conn instanceof SQLiteConnection) {
            ((SQLiteConnection) conn).setBusyTimeout(busyTimeoutMillis);
        } else {
            st.execute(PRAGMA_BUSY_TIMEOUT_DEFAULT);
        }
    }

    private Connection wrapSerializedWriteConnection(final Connection delegate) {
        final AtomicBoolean released = new AtomicBoolean(false);
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                if ("close".equals(name) && (args == null || args.length == 0)) {
                    if (released.compareAndSet(false, true)) {
                        try {
                            delegate.close();
                        } finally {
                            writePermit.release();
                        }
                    }
                    return null;
                }
                if ("isClosed".equals(name) && (args == null || args.length == 0)) {
                    return Boolean.valueOf(released.get() || delegate.isClosed());
                }
                if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?>) {
                    Class<?> iface = (Class<?>) args[0];
                    if (iface.isInstance(proxy)) {
                        return iface.cast(proxy);
                    }
                    return delegate.unwrap(iface);
                }
                if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?>) {
                    Class<?> iface = (Class<?>) args[0];
                    return Boolean.valueOf(iface.isInstance(proxy) || delegate.isWrapperFor(iface));
                }
                try {
                    return method.invoke(delegate, args);
                } catch (InvocationTargetException ex) {
                    throw ex.getTargetException();
                }
            }
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                handler);
    }

    private void ensureOpen() throws SQLException {
        if (closed.get()) {
            throw new SQLException("SqliteHarnessDataSource is closed: " + databasePath);
        }
    }

    private void ensureWritable() throws SQLException {
        if (readOnlyOnly) {
            throw new SQLException("SqliteHarnessDataSource is opened read-only: " + databasePath);
        }
    }

    private void ensureOpenUnchecked() {
        if (closed.get()) {
            throw new HarnessStoreException("SqliteHarnessDataSource is closed: " + databasePath);
        }
    }

    private static Path resolveNativeTmpDir(Path override) {
        return override != null ? override.toAbsolutePath().normalize() : defaultNativeTmpDir();
    }

    private static void configureNativeTmpDir(Path tmpDir) {
        synchronized (NATIVE_TMPDIR_LOCK) {
            try {
                Files.createDirectories(tmpDir);
            } catch (IOException error) {
                throw new HarnessStoreException("cannot create SQLite native tmpdir: " + tmpDir, error);
            }
            System.setProperty(SQLITE_TMPDIR_PROPERTY, tmpDir.toString());
        }
    }

    private static void ensureParentDirectory(Path dbPath) {
        Path parent = dbPath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException error) {
                throw new HarnessStoreException("cannot create SQLite database directory: " + parent, error);
            }
        }
    }

    private static String validateWorkspaceId(String workspaceId) {
        String trimmed = HarnessSupport.requireText(workspaceId, "workspaceId");
        if (".".equals(trimmed) || "..".equals(trimmed) || trimmed.contains("..")
                || !SAFE_WORKSPACE_ID.matcher(trimmed).matches()) {
            throw new HarnessValidationException("invalid workspaceId for SQLite database path: " + trimmed);
        }
        return trimmed;
    }

    private static String querySingleString(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static int querySingleInt(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Preserve primary failure.
            }
        }
    }

    /** Telemetry returned by {@link #checkpointAndVacuum()}. */
    public static final class MaintenanceReport {
        private final String journalMode;
        private final int autoVacuumMode;
        private final int checkpointBusy;
        private final int walLogFrames;
        private final int walCheckpointedFrames;

        public MaintenanceReport(String journalMode,
                                 int autoVacuumMode,
                                 int checkpointBusy,
                                 int walLogFrames,
                                 int walCheckpointedFrames) {
            this.journalMode = journalMode;
            this.autoVacuumMode = autoVacuumMode;
            this.checkpointBusy = checkpointBusy;
            this.walLogFrames = walLogFrames;
            this.walCheckpointedFrames = walCheckpointedFrames;
        }

        public String getJournalMode() {
            return journalMode;
        }

        public int getAutoVacuumMode() {
            return autoVacuumMode;
        }

        public int getCheckpointBusy() {
            return checkpointBusy;
        }

        public int getWalLogFrames() {
            return walLogFrames;
        }

        public int getWalCheckpointedFrames() {
            return walCheckpointedFrames;
        }
    }
}
