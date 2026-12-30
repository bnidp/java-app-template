# A database

```sh
git apply docs/database.md
mise run lock
```

This adds PostgreSQL to the app: the address from `DATABASE_URL` (or the file `DATABASE_URL_FILE` names), a
bounded pool that is closed after the last request, and `app migrate`, which a hook runs before the pods of a
release start. The platform makes the database because of `database: {postgres: {}}`.

`DataSource` is a bean: take it, or a `JdbcClient`, in the constructor of a class. A query ends with its request, which interrupts its thread; the connection is then replaced. Never log its address.
The image is built without a database: no bean may use it before the app starts.
A migration only adds: during a canary, and after a rollback, the version before runs on the new schema.
`/healthz` and `/readyz` do not ask the database: when it is away, requests have to fail as counted 5xx.

Written for the template as it was; when the app has changed, read the diff instead. It passed
`mise run conformance`, which starts a PostgreSQL of the platform's version and runs the hook twice.

```diff
diff --git a/Containerfile b/Containerfile
index 758c5d2..6c81498 100644
--- a/Containerfile
+++ b/Containerfile
@@ -24,6 +24,7 @@ RUN --network=none java -Djarmode=tools -jar /src/build/libs/app.jar extract --d
 # Starts the app until its beans exist, before it listens or needs another system, and keeps the classes it loaded
 # and linked: the start then takes two thirds of the time. The cache fits this JVM, collector and these jars only.
 RUN --network=none PORT=8080 METRICS_PORT=9090 LOG_LEVEL=error SHUTDOWN_DELAY_SECS=0 REQUEST_TIMEOUT_SECS=20 \
+    DATABASE_URL=postgresql://nobody:nothing@localhost:5432/none \
     OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost OTEL_METRICS_EXPORTER=none OTEL_LOGS_EXPORTER=none \
     /runtime/bin/java -XX:AOTCacheOutput=app.aot -Xlog:aot=error -XX:+UseSerialGC -Dspring.context.exit=onRefresh -jar app.jar
 
diff --git a/build.gradle.kts b/build.gradle.kts
index ae518ff..2716333 100644
--- a/build.gradle.kts
+++ b/build.gradle.kts
@@ -23,9 +23,11 @@ repositories { mavenCentral() }
 dependencies {
     implementation(platform(SpringBootPlugin.BOM_COORDINATES))
     implementation("org.springframework.boot:spring-boot-starter-actuator")
+    implementation("org.springframework.boot:spring-boot-starter-jdbc")
     implementation("org.springframework.boot:spring-boot-starter-webmvc")
     implementation("io.opentelemetry:opentelemetry-sdk-extension-autoconfigure")
     runtimeOnly("io.micrometer:micrometer-registry-prometheus")
+    runtimeOnly("org.postgresql:postgresql")
     // With the HTTP client of the JDK instead of a second one.
     runtimeOnly("io.opentelemetry:opentelemetry-exporter-otlp") {
         exclude(module = "opentelemetry-exporter-sender-okhttp")
@@ -62,6 +64,8 @@ tasks.register("downloadDependencies") {
 tasks.test {
     useJUnitPlatform()
     maxHeapSize = "256m"
+    // Tests start the app without a database.
+    systemProperty("spring.profiles.active", "test")
     testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
 }
 
diff --git a/deploy/values.yaml b/deploy/values.yaml
index 02fbcd5..db86023 100644
--- a/deploy/values.yaml
+++ b/deploy/values.yaml
@@ -1,5 +1,32 @@
 # Values of charts/app (bnidp/platform). The platform provides the image (tag and digest), the host and the
 # platform labels: they are not set here.
+database:
+  postgres: {}
+
+hooks:
+  # Before the pods of a release: a migration that fails stops it.
+  migrate:
+    when: before
+    backoffLimit: 2
+    activeDeadlineSeconds: 120
+    containers:
+      migrate:
+        args: [migrate]
+        env: &env
+          PORT:
+            value: "8080"
+          METRICS_PORT:
+            value: "9090"
+          LOG_LEVEL:
+            value: info
+          SHUTDOWN_DELAY_SECS:
+            value: "5"
+          REQUEST_TIMEOUT_SECS:
+            value: "20"
+        resources: &resources
+          cpu: 100m
+          memory: 256Mi
+
 containers:
   app:
     ports:
@@ -7,18 +34,7 @@ containers:
         port: 8080
       metrics:
         port: 9090
-    env:
-      PORT:
-        value: "8080"
-      METRICS_PORT:
-        value: "9090"
-      LOG_LEVEL:
-        value: info
-      SHUTDOWN_DELAY_SECS:
-        value: "5"
-      # With the delay above it has to fit in terminationGracePeriodSeconds, 30 unless set.
-      REQUEST_TIMEOUT_SECS:
-        value: "20"
+    env: *env
     healthChecks:
       liveness:
         httpGet:
@@ -31,9 +47,7 @@ containers:
           port: http
         periodSeconds: 5
     # Memory is requested and the limit. CPU has no limit.
-    resources:
-      cpu: 100m
-      memory: 256Mi
+    resources: *resources
     securityContext:
       runAsNonRoot: true
       readOnlyRootFilesystem: true
diff --git a/src/main/java/service/Main.java b/src/main/java/service/Main.java
index ff4975a..f8e69fb 100644
--- a/src/main/java/service/Main.java
+++ b/src/main/java/service/Main.java
@@ -1,6 +1,8 @@
 package service;
 
 import ch.qos.logback.classic.Level;
+import java.io.IOException;
+import java.sql.SQLException;
 import java.time.Duration;
 import java.util.List;
 import java.util.Objects;
@@ -18,11 +20,16 @@ class Main {
     private static final Logger LOG = LoggerFactory.getLogger(Main.class);
 
     static void main(String[] arguments) {
-        if (arguments.length > 0) {
-            fail("unknown arguments " + List.of(arguments));
+        var migrating = List.of(arguments).equals(List.of("migrate"));
+        if (arguments.length > 0 && !migrating) {
+            fail("unknown arguments %s; usage: app.jar [migrate]".formatted(List.of(arguments)));
         }
         try {
             var settings = Settings.read(System.getenv());
+            if (migrating) {
+                migrate(settings);
+                return;
+            }
             var context = start(settings);
             Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(context, settings.shutdownDelay())));
         } catch (Settings.SettingsException exception) {
@@ -30,6 +37,15 @@ class Main {
         }
     }
 
+    private static void migrate(Settings settings) {
+        try (var database = Store.connect(settings.databaseUrl())) {
+            Store.migrate(database);
+        } catch (SQLException | IOException exception) {
+            LOG.error("migration failed", exception);
+            System.exit(1);
+        }
+    }
+
     static ConfigurableApplicationContext start(Settings settings) {
         var application = new SpringApplication(Main.class);
         // Spring's own hook would leave the exit code to the JVM, see `stop`.
diff --git a/src/main/java/service/Settings.java b/src/main/java/service/Settings.java
index a165781..c57e635 100644
--- a/src/main/java/service/Settings.java
+++ b/src/main/java/service/Settings.java
@@ -13,11 +13,18 @@ import java.util.function.Function;
  * name of the variable, it is never replaced by a default. The values are in deploy/values.yaml for the cluster and in
  * the task `dev` of mise.toml for a laptop.
  *
+ * @param databaseUrl address and password of the database; the platform sets it. Never logged.
  * @param shutdownDelay how long to keep serving after SIGTERM with /readyz failing, so that the endpoint is removed from
  *     the Service before connections are refused
  * @param requestTimeout upper bound of a request, and of the requests still open when the delay is over
  */
-record Settings(int port, int metricsPort, Level logLevel, Duration shutdownDelay, Duration requestTimeout) {
+record Settings(
+        int port,
+        int metricsPort,
+        Level logLevel,
+        String databaseUrl,
+        Duration shutdownDelay,
+        Duration requestTimeout) {
 
     private static final Map<String, Level> LOG_LEVELS =
             Map.of("debug", Level.DEBUG, "info", Level.INFO, "warn", Level.WARN, "error", Level.ERROR);
@@ -38,6 +45,7 @@ record Settings(int port, int metricsPort, Level logLevel, Duration shutdownDela
                 parsed(environment, "PORT", Settings::port),
                 parsed(environment, "METRICS_PORT", Settings::port),
                 parsed(environment, "LOG_LEVEL", Settings::logLevel),
+                setting(environment, "DATABASE_URL"),
                 parsed(environment, "SHUTDOWN_DELAY_SECS", text -> Duration.ofSeconds(integer(text, 0, 3600))),
                 parsed(environment, "REQUEST_TIMEOUT_SECS", text -> Duration.ofSeconds(integer(text, 1, 3600))));
         if (settings.port == settings.metricsPort) {
diff --git a/src/main/java/service/Store.java b/src/main/java/service/Store.java
new file mode 100644
index 0000000..ab60641
--- /dev/null
+++ b/src/main/java/service/Store.java
@@ -0,0 +1,128 @@
+package service;
+
+import com.zaxxer.hikari.HikariConfig;
+import com.zaxxer.hikari.HikariDataSource;
+import java.io.IOException;
+import java.net.URI;
+import java.net.URLDecoder;
+import java.nio.charset.StandardCharsets;
+import java.sql.Connection;
+import java.sql.SQLException;
+import java.time.Duration;
+import java.util.Arrays;
+import java.util.Comparator;
+import javax.sql.DataSource;
+import org.springframework.context.SmartLifecycle;
+import org.springframework.context.annotation.Bean;
+import org.springframework.context.annotation.Configuration;
+import org.springframework.context.annotation.Profile;
+import org.springframework.core.io.Resource;
+import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
+
+/** PostgreSQL: a bounded pool, and the migrations. */
+@Configuration(proxyBeanMethods = false)
+class Store {
+
+    /** Closed by Spring after the last request. It connects when it is used first. */
+    @Bean
+    static HikariDataSource dataSource(Settings settings) {
+        return connect(settings.databaseUrl());
+    }
+
+    /** The start fails when the database does not answer, so that a version that cannot reach it never gets ready. */
+    @Bean
+    @Profile("!test")
+    static SmartLifecycle databaseAnswers(DataSource database) {
+        return new SmartLifecycle() {
+            private volatile boolean running;
+
+            @Override
+            public void start() {
+                try (var _ = database.getConnection()) {
+                    running = true;
+                } catch (SQLException exception) {
+                    throw new IllegalStateException("cannot reach the database", exception);
+                }
+            }
+
+            @Override
+            public void stop() {
+                running = false;
+            }
+
+            @Override
+            public boolean isRunning() {
+                return running;
+            }
+
+            // Before the server listens.
+            @Override
+            public int getPhase() {
+                return 0;
+            }
+        };
+    }
+
+    static HikariDataSource connect(String url) {
+        var config = new HikariConfig();
+        // The driver takes user and password apart from the address. An error must not have them.
+        try {
+            var uri = URI.create(url);
+            var user = uri.getRawUserInfo().split(":", 2);
+            config.setJdbcUrl("jdbc:postgresql://%s:%d%s".formatted(uri.getHost(), uri.getPort(), uri.getPath()));
+            config.setUsername(URLDecoder.decode(user[0], StandardCharsets.UTF_8));
+            config.setPassword(URLDecoder.decode(user[1], StandardCharsets.UTF_8));
+        } catch (IllegalArgumentException | NullPointerException | ArrayIndexOutOfBoundsException _) {
+            throw new Settings.SettingsException(
+                    "DATABASE_URL is not like postgresql://<user>:<password>@<host>:<port>/<database>");
+        }
+        // Of one pod. Postgres takes 100, and a canary doubles the pods.
+        config.setMaximumPoolSize(5);
+        config.setMinimumIdle(1);
+        // A connection is not kept for ever: the database can move behind its name.
+        config.setMaxLifetime(Duration.ofMinutes(30).toMillis());
+        config.setIdleTimeout(Duration.ofMinutes(5).toMillis());
+        // A request fails rather than wait longer for a connection.
+        config.setConnectionTimeout(Duration.ofSeconds(5).toMillis());
+        config.setInitializationFailTimeout(-1);
+        return new HikariDataSource(config);
+    }
+
+    /**
+     * Applies the files of migrations/ that the database does not have yet, by name. During a canary and after a
+     * rollback the version before runs on the new schema: a migration only adds. What nothing uses any more goes in a
+     * later release.
+     */
+    static void migrate(DataSource database) throws SQLException, IOException {
+        var files = new PathMatchingResourcePatternResolver().getResources("classpath:migrations/*.sql");
+        Arrays.sort(files, Comparator.comparing(Resource::getFilename));
+        try (var connection = database.getConnection()) {
+            connection.setAutoCommit(false);
+            // One at a time; the lock ends with the transaction.
+            execute(connection, "SELECT pg_advisory_xact_lock(1)");
+            execute(connection, """
+                    CREATE TABLE IF NOT EXISTS migrations
+                      (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())""");
+            for (var file : files) {
+                if (isNew(connection, file)) {
+                    execute(connection, file.getContentAsString(StandardCharsets.UTF_8));
+                }
+            }
+            connection.commit();
+        }
+    }
+
+    private static boolean isNew(Connection connection, Resource file) throws SQLException {
+        try (var insert =
+                connection.prepareStatement("INSERT INTO migrations (name) VALUES (?) ON CONFLICT DO NOTHING")) {
+            insert.setString(1, file.getFilename());
+            return insert.executeUpdate() == 1;
+        }
+    }
+
+    private static void execute(Connection connection, String sql) throws SQLException {
+        try (var statement = connection.createStatement()) {
+            statement.execute(sql);
+        }
+    }
+}
diff --git a/src/main/resources/migrations/0001_greetings.sql b/src/main/resources/migrations/0001_greetings.sql
new file mode 100644
index 0000000..1a09209
--- /dev/null
+++ b/src/main/resources/migrations/0001_greetings.sql
@@ -0,0 +1,5 @@
+CREATE TABLE greetings (
+    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
+    name       text        NOT NULL,
+    created_at timestamptz NOT NULL DEFAULT now()
+);
diff --git a/src/test/java/service/ServiceTest.java b/src/test/java/service/ServiceTest.java
index 004160d..632f511 100644
--- a/src/test/java/service/ServiceTest.java
+++ b/src/test/java/service/ServiceTest.java
@@ -41,7 +41,8 @@ class ServiceTest {
 
     @BeforeAll
     static void start() {
-        service = Main.start(new Settings(0, 0, Level.INFO, Duration.ZERO, Duration.ofSeconds(1)));
+        service = Main.start(new Settings(
+                0, 0, Level.INFO, "postgresql://app:x@localhost:1/app", Duration.ZERO, Duration.ofSeconds(1)));
     }
 
     @AfterAll
@@ -106,7 +107,8 @@ class ServiceTest {
 
     @Test
     void connectionsEndWithTheirAnswerWhileDraining() throws Exception {
-        try (var draining = Main.start(new Settings(0, 0, Level.INFO, Duration.ZERO, Duration.ofSeconds(1)))) {
+        try (var draining = Main.start(new Settings(
+                0, 0, Level.INFO, "postgresql://app:x@localhost:1/app", Duration.ZERO, Duration.ofSeconds(1)))) {
             var readiness = draining.getBean(Readiness.class);
             assertThat(get(draining, "/healthz").headers().firstValue("connection"))
                     .isEmpty();
diff --git a/src/test/java/service/SettingsTest.java b/src/test/java/service/SettingsTest.java
index 17071b2..166671c 100644
--- a/src/test/java/service/SettingsTest.java
+++ b/src/test/java/service/SettingsTest.java
@@ -23,17 +23,32 @@ class SettingsTest {
             "PORT", "8080",
             "METRICS_PORT", "9090",
             "LOG_LEVEL", "warn",
+            "DATABASE_URL", "postgresql://app:x@localhost:5432/app",
             "SHUTDOWN_DELAY_SECS", "2",
             "REQUEST_TIMEOUT_SECS", "20");
 
     @Test
     void complete() {
         assertThat(Settings.read(COMPLETE))
-                .isEqualTo(new Settings(8080, 9090, Level.WARN, Duration.ofSeconds(2), Duration.ofSeconds(20)));
+                .isEqualTo(new Settings(
+                        8080,
+                        9090,
+                        Level.WARN,
+                        "postgresql://app:x@localhost:5432/app",
+                        Duration.ofSeconds(2),
+                        Duration.ofSeconds(20)));
     }
 
     @ParameterizedTest
-    @ValueSource(strings = {"PORT", "METRICS_PORT", "LOG_LEVEL", "SHUTDOWN_DELAY_SECS", "REQUEST_TIMEOUT_SECS"})
+    @ValueSource(
+            strings = {
+                "PORT",
+                "METRICS_PORT",
+                "LOG_LEVEL",
+                "DATABASE_URL",
+                "SHUTDOWN_DELAY_SECS",
+                "REQUEST_TIMEOUT_SECS"
+            })
     void everyVariableIsRequiredAndTheErrorNamesIt(String name) {
         var environment = new HashMap<>(COMPLETE);
         environment.remove(name);
```
