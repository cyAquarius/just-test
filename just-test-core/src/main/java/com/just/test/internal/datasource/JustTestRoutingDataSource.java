package com.just.test.internal.datasource;

import com.just.test.internal.context.CaseExecutionContext;
import com.just.test.internal.h2.H2FunctionRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.JdbcUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 按执行 case 路由的 H2 数据源。每个 case 对应一个独立的 H2 内存数据库。
 *
 * <p>数据库数量 = 当前活动 case 数量。case 结束时会释放对应的内存数据库，
 * 因此线程复用不会复用上一个 case 的数据。</p>
 */
public class JustTestRoutingDataSource extends AbstractDataSource implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(JustTestRoutingDataSource.class);

    private static final AtomicLong INSTANCE_SEQUENCE = new AtomicLong();
    private static final String SCHEMA_CLONE_PROPERTY = "justtest.schema.clone";
    /**
     * {@code beginCase} 仍持有读锁直到 {@code releaseCurrentCase}（#44）。
     * 漏释放或跨线程不归还时，销毁不能再无限挂起整个套件。
     */
    static final long DESTROY_LOCK_TIMEOUT_SECONDS = 60L;

    /**
     * 销毁超时的 ERROR 标记。Spring {@code DisposableBeanAdapter} 会吞掉
     * {@code DisposableBean.destroy()} 的异常并只打 WARN，上下文关闭路径上
     * 套件不会因此失败；这条 ERROR 是还能看见的诊断（#140）。
     */
    static final String DESTROY_TIMEOUT_MARKER = "[JustTest] DESTROY TIMEOUT";

    private final String urlTemplate;
    private final String instanceKey = "justtest_" + INSTANCE_SEQUENCE.incrementAndGet();
    private final ConcurrentHashMap<String, CaseDataSource> dataSources = new ConcurrentHashMap<>();
    private final Set<String> initializedSchemas = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean destroyed = new AtomicBoolean();
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();
    private final ThreadLocal<Boolean> caseLease = new ThreadLocal<>();
    /** 当前仍持有 case 读锁的线程 → executionId。只用于 destroy 超时诊断。 */
    private final ConcurrentHashMap<Thread, String> caseLeaseOwners = new ConcurrentHashMap<Thread, String>();
    private final Object templateLock = new Object();
    /**
     * 仅供契约测试通过反射触发或观测 schema 克隆。
     * 字段会随类文件发布，但不是消费方可依赖的 API。
     */
    private final AtomicBoolean forceCloneFailureForTests = new AtomicBoolean();
    private final AtomicLong cloneCount = new AtomicLong();
    private final AtomicLong fallbackCount = new AtomicLong();
    private final AtomicLong scriptCaptureCount = new AtomicLong();
    private SingleConnectionDataSource templateDataSource;
    private List<SchemaInitializer.SchemaStatement> templateSchema;
    private List<String> cachedCloneScript;

    /**
     * @param urlTemplate H2 URL 模板，{key} 占位符在运行时替换为 case 标识。
     *                    示例：jdbc:h2:mem:{key};MODE=MySQL
     */
    public JustTestRoutingDataSource(String urlTemplate) {
        this.urlTemplate = urlTemplate;
    }

    /**
     * 获取当前 case 对应的数据库标识（用于 SchemaInitializer 判断是否已初始化）。
     */
    public String currentDbKey() {
        lifecycleLock.readLock().lock();
        try {
            assertNotDestroyed();
            return instanceKey + "_" + sanitizeCaseId(CaseExecutionContext.requireCaseId());
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        return getConnection("sa", "");
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        lifecycleLock.readLock().lock();
        try {
            return resolve().open(username, password);
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    private CaseDataSource resolve() {
        lifecycleLock.readLock().lock();
        try {
            String key = currentDbKey();
            return dataSources.compute(key, (k, existing) -> {
                if (existing != null && isUsable(existing)) {
                    return existing;
                }
                if (existing != null) {
                    initializedSchemas.remove(k);
                    try {
                        existing.destroy();
                    } catch (Exception e) {
                        log.debug("[JustTest] Failed to destroy unusable H2 database for case [{}]", k, e);
                    }
                }
                return new CaseDataSource(urlTemplate.replace("{key}", k));
            });
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    /**
     * 将当前线程的 JustTest case 注册为活动使用方。ApplicationContext 销毁会等待
     * 已注册的 case 释放数据库，避免关闭后的旧引用重新创建空 H2。
     */
    public void beginCase() {
        if (caseLease.get() != null) {
            throw new IllegalStateException("[JustTest] A database case is already active on this thread.");
        }
        lifecycleLock.readLock().lock();
        try {
            assertNotDestroyed();
            caseLease.set(Boolean.TRUE);
            caseLeaseOwners.put(Thread.currentThread(), CaseExecutionContext.requireCaseId());
        } catch (RuntimeException e) {
            caseLease.remove();
            caseLeaseOwners.remove(Thread.currentThread());
            lifecycleLock.readLock().unlock();
            throw e;
        }
    }

    boolean beginSchemaInitialization() {
        return initializedSchemas.add(currentDbKey());
    }

    void initializeCaseSchema(JdbcTemplate jdbcTemplate, List<SchemaInitializer.SchemaStatement> cleanedDdls) {
        lifecycleLock.readLock().lock();
        try {
            assertNotDestroyed();
            if (!isSchemaCloneEnabled()) {
                SchemaInitializer.executeCachedDdl(jdbcTemplate, cleanedDdls);
                H2FunctionRegistrar.register(jdbcTemplate);
                return;
            }

            synchronized (templateLock) {
                ensureTemplate(cleanedDdls);
                try {
                    replayCachedCloneScript(jdbcTemplate);
                    H2FunctionRegistrar.register(jdbcTemplate);
                    cloneCount.incrementAndGet();
                } catch (Exception cloneFailure) {
                    log.warn("[JustTest] Failed to clone schema for case [{}], "
                                    + "falling back to cached DDL replay",
                            currentDbKey(), cloneFailure);
                    recreateCurrentCaseDataSource();
                    SchemaInitializer.executeCachedDdl(jdbcTemplate, cleanedDdls);
                    H2FunctionRegistrar.register(jdbcTemplate);
                    fallbackCount.incrementAndGet();
                }
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    void schemaInitializationFailed() {
        lifecycleLock.readLock().lock();
        try {
            String key = currentDbKey();
            initializedSchemas.remove(key);
            CaseDataSource dataSource = dataSources.remove(key);
            if (dataSource != null) {
                dataSource.destroy();
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    public void releaseCurrentCase() {
        boolean ownsLease = caseLease.get() != null;
        if (!ownsLease) {
            lifecycleLock.readLock().lock();
        }
        try {
            String key = currentDbKey();
            CaseDataSource dataSource = dataSources.remove(key);
            initializedSchemas.remove(key);
            if (dataSource != null) {
                dataSource.destroy();
            }
        } finally {
            if (ownsLease) {
                caseLease.remove();
                caseLeaseOwners.remove(Thread.currentThread());
            }
            lifecycleLock.readLock().unlock();
        }
    }

    @Override
    public void destroy() {
        destroyWithin(DESTROY_LOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * 在限定时间内取得生命周期写锁后销毁。超时则失败，并带上仍持有 case 读锁的线程和 executionId。
     * 抛出前先打 ERROR：Spring {@code DisposableBeanAdapter} 会接住这次异常。
     * 不改变读/写锁模型，也不改变 {@code templateLock} 的串行方式。
     */
    void destroyWithin(long timeout, TimeUnit unit) {
        boolean acquired;
        try {
            acquired = lifecycleLock.writeLock().tryLock(timeout, unit);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "[JustTest] Interrupted while waiting to destroy the database.", interrupted);
        }
        if (!acquired) {
            String diagnosis = diagnoseLifecycleLock();
            log.error("{}: timed out after {} {} waiting to destroy the database. "
                            + "A case lease or other lifecycle read lock is still held. "
                            + "Spring DisposableBeanAdapter logs this destroy failure as WARN "
                            + "during context close. {}",
                    DESTROY_TIMEOUT_MARKER, Long.valueOf(timeout), unit, diagnosis);
            throw new IllegalStateException(
                    "[JustTest] Timed out after " + timeout + " " + unit
                            + " waiting to destroy the database. "
                            + "A case lease or other lifecycle read lock is still held. "
                            + diagnosis);
        }
        try {
            if (!destroyed.compareAndSet(false, true)) {
                return;
            }
            dataSources.values().forEach(CaseDataSource::destroy);
            dataSources.clear();
            initializedSchemas.clear();
            synchronized (templateLock) {
                destroyTemplate();
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private String diagnoseLifecycleLock() {
        StringBuilder diagnosis = new StringBuilder();
        diagnosis.append("readLockCount=").append(lifecycleLock.getReadLockCount());
        diagnosis.append(", writeLocked=").append(lifecycleLock.isWriteLocked());
        diagnosis.append(", queuedThreads=").append(lifecycleLock.getQueueLength());
        diagnosis.append(", caseLeases=");
        if (caseLeaseOwners.isEmpty()) {
            diagnosis.append("none");
            return diagnosis.toString();
        }
        diagnosis.append('[');
        boolean first = true;
        for (Map.Entry<Thread, String> owner : caseLeaseOwners.entrySet()) {
            if (!first) {
                diagnosis.append("; ");
            }
            first = false;
            Thread thread = owner.getKey();
            diagnosis.append("thread=").append(thread.getName());
            diagnosis.append(", threadId=").append(thread.getId());
            diagnosis.append(", state=").append(thread.getState());
            diagnosis.append(", executionId=").append(owner.getValue());
        }
        diagnosis.append(']');
        return diagnosis.toString();
    }

    private void assertNotDestroyed() {
        if (destroyed.get()) {
            throw new IllegalStateException("[JustTest] Database access attempted after its ApplicationContext was destroyed.");
        }
    }

    private static final class CaseDataSource extends SingleConnectionDataSource {
        private final List<Connection> connections = new ArrayList<>();

        CaseDataSource(String url) {
            super(url, "sa", "", true);
        }

        synchronized Connection open(String username, String password) throws SQLException {
            getConnection(); // 保活连接只由框架持有。
            for (Iterator<Connection> iterator = connections.iterator(); iterator.hasNext();) {
                if (iterator.next().isClosed()) {
                    iterator.remove();
                }
            }
            Connection connection = DriverManager.getConnection(getUrl(), username, password);
            connections.add(connection);
            return connection;
        }

        @Override
        public synchronized void destroy() {
            for (Connection connection : connections) {
                JdbcUtils.closeConnection(connection);
            }
            connections.clear();
            super.destroy();
        }
    }

    private SingleConnectionDataSource createDataSource(String key, String url) {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl(url);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setSuppressClose(true);
        log.debug("[JustTest] Created H2 database for case [{}]: {}", key, url);
        return dataSource;
    }

    private void ensureTemplate(List<SchemaInitializer.SchemaStatement> cleanedDdls) {
        if (templateDataSource != null
                && templateSchema.equals(cleanedDdls)
                && isUsable(templateDataSource)) {
            return;
        }

        destroyTemplate();
        SingleConnectionDataSource candidate = createDataSource(
                instanceKey + "_template", templateUrl());
        try {
            JdbcTemplate templateJdbcTemplate = new JdbcTemplate(candidate);
            SchemaInitializer.executeCachedDdl(templateJdbcTemplate, cleanedDdls);
            H2FunctionRegistrar.register(templateJdbcTemplate);
            templateDataSource = candidate;
            templateSchema = Collections.unmodifiableList(new ArrayList<>(cleanedDdls));
            log.info("[JustTest] Initialized schema template for data source [{}]", instanceKey);
        } catch (RuntimeException failure) {
            // 失败的候选库不会保存在 templateDataSource，后续 destroy 无法再关闭它。
            shutdownTemplateDatabase(candidate);
            candidate.destroy();
            throw failure;
        }
    }

    private void clearTemplateObjects(SingleConnectionDataSource dataSource) {
        try {
            new JdbcTemplate(dataSource).execute("DROP ALL OBJECTS");
        } catch (Exception cleanupFailure) {
            log.debug("[JustTest] Failed to clear schema template", cleanupFailure);
        }
    }

    private void replayCachedCloneScript(JdbcTemplate caseJdbcTemplate) {
        if (forceCloneFailureForTests.compareAndSet(true, false)) {
            throw new IllegalStateException("Forced schema clone failure");
        }
        ensureCachedCloneScript();
        List<String> script = cachedCloneScript;
        if (script == null || script.isEmpty()) {
            throw new IllegalStateException("Schema template produced an empty clone script");
        }

        caseJdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            try (Statement statement = connection.createStatement()) {
                for (String sql : script) {
                    statement.execute(sql);
                }
            }
            return null;
        });
    }

    private void ensureCachedCloneScript() {
        if (cachedCloneScript != null && !cachedCloneScript.isEmpty()) {
            return;
        }
        if (templateDataSource == null) {
            throw new IllegalStateException("Schema template is not available");
        }

        List<String> script = new JdbcTemplate(templateDataSource).execute(
                (ConnectionCallback<List<String>>) connection -> {
                    List<String> statements = new ArrayList<>();
                    try (Statement statement = connection.createStatement();
                         ResultSet resultSet = statement.executeQuery("SCRIPT SIMPLE NOSETTINGS")) {
                        while (resultSet.next()) {
                            String sql = resultSet.getString(1);
                            if (sql != null && !sql.trim().isEmpty()) {
                                statements.add(sql);
                            }
                        }
                    }
                    return statements;
                });
        scriptCaptureCount.incrementAndGet();
        if (script == null || script.isEmpty()) {
            throw new IllegalStateException("Schema template produced an empty clone script");
        }
        cachedCloneScript = Collections.unmodifiableList(new ArrayList<>(script));
    }

    private void recreateCurrentCaseDataSource() {
        String key = currentDbKey();
        CaseDataSource dataSource = dataSources.remove(key);
        if (dataSource != null) {
            dataSource.destroy();
        }
    }

    /**
     * 只在模板不再被克隆使用时调用。调用方持有 {@code templateLock}；
     * {@code destroy()} 还会先取得写锁，因此不会和正在进行的 SCRIPT 重放重叠。
     * {@code DB_CLOSE_DELAY=-1} 仍然只服务克隆期间的模板保活（#16），释放时用 SHUTDOWN 交还内存库。
     */
    private void destroyTemplate() {
        if (templateDataSource != null) {
            SingleConnectionDataSource dataSource = templateDataSource;
            templateDataSource = null;
            shutdownTemplateDatabase(dataSource);
            dataSource.destroy();
        }
        templateSchema = null;
        cachedCloneScript = null;
    }

    private void shutdownTemplateDatabase(SingleConnectionDataSource dataSource) {
        if (executeShutdown(dataSource)) {
            return;
        }
        // Boot 2 在上下文关闭时可能已经关掉模板连接。DB_CLOSE_DELAY=-1 仍留着内存库，
        // 所以用 IFEXISTS 再连一次只为执行 SHUTDOWN，连不上就不会新建数据库。
        String url = dataSource.getUrl();
        if (url != null && shutdownExistingDatabase(url)) {
            return;
        }
        log.warn("[JustTest] Failed to shut down schema template database; "
                + "falling back to DROP ALL OBJECTS");
        clearTemplateObjects(dataSource);
    }

    private boolean shutdownExistingDatabase(String url) {
        SingleConnectionDataSource probe = createDataSource(
                instanceKey + "_template_shutdown",
                url + (url.endsWith(";") ? "" : ";") + "IFEXISTS=TRUE");
        try {
            return executeShutdown(probe);
        } finally {
            probe.destroy();
        }
    }

    private boolean executeShutdown(SingleConnectionDataSource dataSource) {
        try {
            new JdbcTemplate(dataSource).execute("SHUTDOWN");
            return true;
        } catch (RuntimeException shutdownFailure) {
            log.debug("[JustTest] Schema template SHUTDOWN did not complete on this connection",
                    shutdownFailure);
            return false;
        }
    }

    private String templateUrl() {
        String url = urlTemplate.replace("{key}", instanceKey + "_template");
        String upperCaseUrl = url.toUpperCase(Locale.ROOT);
        if (upperCaseUrl.contains("DB_CLOSE_DELAY")) {
            return url;
        }
        return url + (url.endsWith(";") ? "" : ";") + "DB_CLOSE_DELAY=-1";
    }

    private boolean isSchemaCloneEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(SCHEMA_CLONE_PROPERTY, "true"));
    }

    private boolean isUsable(SingleConnectionDataSource dataSource) {
        Connection connection = null;
        try {
            connection = dataSource.getConnection();
            return connection != null && !connection.isClosed() && connection.isValid(1);
        } catch (Exception e) {
            log.warn("[JustTest] Replacing unusable H2 database for case", e);
            return false;
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception e) {
                    log.debug("[JustTest] Failed to close H2 connection health-check handle", e);
                }
            }
        }
    }

    /**
     * 清理 executionId 中不适合作为数据库名的字符。
     * 这里的标识是 {@link com.just.test.context.CaseContext} 的 UUID executionId，不是线程名。
     * H2 内存数据库名只允许字母、数字和下划线。
     */
    private static String sanitizeCaseId(String name) {
        return name.replaceAll("[^a-zA-Z0-9]", "_");
    }
}
