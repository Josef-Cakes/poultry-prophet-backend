package com.poultryprophet.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Each test creates its own disposable database; V36 targets public explicitly. */
@EnabledIfEnvironmentVariable(named = "POULTRY_DISPOSABLE_DB_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:(25432|25436)/poultry_prophet_validation")
class DisposableV36MigrationIntegrationTest {
    private static final String USER = "poultry_validation";
    private static final String PASSWORD = "local-disposable-only";

    @Test
    void allowsIndependentlyMissingMeasurementsWithoutChangingExistingValues() throws Exception {
        withDatabase(url -> {
            execute(url, "CREATE TABLE public.daily_record (id bigint PRIMARY KEY, temperaturec double precision NOT NULL, "
                    + "feed_intakeg double precision NOT NULL, water_intake_ml double precision NOT NULL)");
            execute(url, "INSERT INTO public.daily_record VALUES (1, 30, 500, 1000)");
            Flyway flyway = flyway(url);
            flyway.baseline();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            flyway.validate();
            execute(url, "INSERT INTO public.daily_record VALUES (2, 31.5, NULL, NULL), (3, NULL, 120, NULL), "
                    + "(4, NULL, NULL, 900), (5, NULL, NULL, NULL)");
            try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
                 var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT count(*), count(temperaturec), count(feed_intakeg), "
                         + "count(water_intake_ml), sum(temperaturec), sum(feed_intakeg), sum(water_intake_ml) FROM public.daily_record")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(5);
                assertThat(rows.getInt(2)).isEqualTo(2);
                assertThat(rows.getInt(3)).isEqualTo(2);
                assertThat(rows.getInt(4)).isEqualTo(2);
                assertThat(rows.getDouble(5)).isEqualTo(61.5);
                assertThat(rows.getDouble(6)).isEqualTo(620);
                assertThat(rows.getDouble(7)).isEqualTo(1900);
            }
        });
    }

    @Test
    void missingExpectedColumnRollsBackEveryConstraintChange() throws Exception {
        withDatabase(url -> {
            execute(url, "CREATE TABLE public.daily_record (id bigint PRIMARY KEY, temperaturec double precision NOT NULL, "
                    + "feed_intakeg double precision NOT NULL)");
            Flyway flyway = flyway(url);
            flyway.baseline();
            assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class);
            assertThat(requiredMeasurementColumns(url)).isEqualTo(2);
        });
    }

    @Test
    void unexpectedColumnTypeDoesNotAlterTheTable() throws Exception {
        withDatabase(url -> {
            execute(url, "CREATE TABLE public.daily_record (id bigint PRIMARY KEY, temperaturec text NOT NULL, "
                    + "feed_intakeg double precision NOT NULL, water_intake_ml double precision NOT NULL)");
            Flyway flyway = flyway(url);
            flyway.baseline();
            assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class);
            assertThat(requiredMeasurementColumns(url)).isEqualTo(3);
        });
    }

    private static int requiredMeasurementColumns(String url) throws Exception {
        try (var connection = DriverManager.getConnection(url, USER, PASSWORD);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT count(*) FROM information_schema.columns WHERE table_schema='public' "
                     + "AND table_name='daily_record' AND column_name IN ('temperaturec','feed_intakeg','water_intake_ml') "
                     + "AND is_nullable='NO'")) {
            assertThat(rows.next()).isTrue();
            return rows.getInt(1);
        }
    }

    private static Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, USER, PASSWORD).schemas("public").defaultSchema("public")
                .baselineVersion("35").target("36").locations("classpath:db/reviewed-migration").cleanDisabled(true).load();
    }

    private static void execute(String url, String sql) throws Exception {
        try (var connection = DriverManager.getConnection(url, USER, PASSWORD); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void withDatabase(Check check) throws Exception {
        String admin = System.getenv("POULTRY_DISPOSABLE_DB_URL");
        if (!admin.matches("jdbc:postgresql://127\\.0\\.0\\.1:(25432|25436)/poultry_prophet_validation")) {
            throw new IllegalStateException("Disposable database required");
        }
        String name = "v36_check_" + UUID.randomUUID().toString().replace("-", "");
        execute(admin, "CREATE DATABASE " + name);
        try {
            check.run(admin.substring(0, admin.lastIndexOf('/') + 1) + name);
        } finally {
            execute(admin, "DROP DATABASE " + name + " WITH (FORCE)");
        }
    }

    @FunctionalInterface
    private interface Check { void run(String url) throws Exception; }
}
