package com.poultryprophet.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V35 explicitly targets public, so every test creates its own disposable database. */
@EnabledIfEnvironmentVariable(named = "POULTRY_DISPOSABLE_DB_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:(25432|25436)/poultry_prophet_validation")
class DisposableV35MigrationIntegrationTest {
    private static final String USER = "poultry_validation";
    private static final String PASSWORD = "local-disposable-only";

    @Test
    void appliesOnceAndPreservesExistingTasks() throws Exception {
        withDisposableDatabase(url -> {
            execute(url, "CREATE TABLE public.handler_task (id bigint PRIMARY KEY, status text NOT NULL, completion_note text)");
            execute(url, "INSERT INTO public.handler_task VALUES (1, 'COMPLETED', 'existing message')");
            Flyway flyway = flyway(url);
            flyway.baseline();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            flyway.validate();
            try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
                 var statement = connection.createStatement();
                 var task = statement.executeQuery("SELECT id, status, completion_note, deleted_at, deleted_by FROM public.handler_task")) {
                assertThat(task.next()).isTrue();
                assertThat(task.getLong(1)).isEqualTo(1);
                assertThat(task.getString(2)).isEqualTo("COMPLETED");
                assertThat(task.getString(3)).isEqualTo("existing message");
                assertThat(task.getObject(4)).isNull();
                assertThat(task.getObject(5)).isNull();
                assertThat(task.next()).isFalse();
            }
            try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
                 var statement = connection.createStatement();
                 var columns = statement.executeQuery("SELECT column_name, data_type, is_nullable FROM information_schema.columns "
                         + "WHERE table_schema='public' AND table_name='handler_task' AND column_name IN ('deleted_at','deleted_by') ORDER BY column_name")) {
                assertThat(columns.next()).isTrue();
                assertThat(columns.getString(1)).isEqualTo("deleted_at");
                assertThat(columns.getString(2)).isEqualTo("timestamp with time zone");
                assertThat(columns.getString(3)).isEqualTo("YES");
                assertThat(columns.next()).isTrue();
                assertThat(columns.getString(1)).isEqualTo("deleted_by");
                assertThat(columns.getString(2)).isEqualTo("bigint");
                assertThat(columns.getString(3)).isEqualTo("YES");
                assertThat(columns.next()).isFalse();
            }
        });
    }

    @Test
    void conflictingColumnRollsBackTheWholeMigration() throws Exception {
        withDisposableDatabase(url -> {
            execute(url, "CREATE TABLE public.handler_task (id bigint PRIMARY KEY, deleted_by text)");
            execute(url, "INSERT INTO public.handler_task VALUES (1, 'preserve existing')");
            Flyway flyway = flyway(url);
            flyway.baseline();
            assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class);
            try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
                 var statement = connection.createStatement();
                 var columns = statement.executeQuery("SELECT column_name FROM information_schema.columns WHERE table_schema='public' "
                         + "AND table_name='handler_task' AND column_name='deleted_at'")) {
                assertThat(columns.next()).isFalse();
            }
            try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
                 var statement = connection.createStatement();
                 var task = statement.executeQuery("SELECT deleted_by FROM public.handler_task WHERE id=1")) {
                assertThat(task.next()).isTrue();
                assertThat(task.getString(1)).isEqualTo("preserve existing");
            }
        });
    }

    private static Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, USER, PASSWORD)
                .schemas("public").defaultSchema("public").baselineVersion("34").target("35")
                .locations("classpath:db/reviewed-migration").cleanDisabled(true).load();
    }

    private static void execute(String url, String sql) throws Exception {
        try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void withDisposableDatabase(DatabaseCheck check) throws Exception {
        String adminUrl = System.getenv("POULTRY_DISPOSABLE_DB_URL");
        if (!adminUrl.matches("jdbc:postgresql://127\\.0\\.0\\.1:(25432|25436)/poultry_prophet_validation")) {
            throw new IllegalStateException("An explicitly disposable local database is required");
        }
        String name = "v35_check_" + UUID.randomUUID().toString().replace("-", "");
        execute(adminUrl, "CREATE DATABASE " + name);
        try {
            check.run(adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + name);
        } finally {
            execute(adminUrl, "DROP DATABASE " + name + " WITH (FORCE)");
        }
    }

    @FunctionalInterface
    private interface DatabaseCheck {
        void run(String url) throws Exception;
    }
}
