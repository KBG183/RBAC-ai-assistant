package com.enterprise.assistant.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class DevSeedInitializerTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(BCryptPasswordEncoder.class, BCryptPasswordEncoder::new)
            .withUserConfiguration(DevSeedInitializer.class);

    @Test
    void isNotRegisteredOutsideDevProfile() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(DevSeedInitializer.class));
        contextRunner.withPropertyValues("spring.profiles.active=ci")
                .run(context -> assertThat(context).doesNotHaveBean(DevSeedInitializer.class));
    }

    @Test
    void isRegisteredOnlyInDevProfileWhenExplicitlyEnabled() {
        contextRunner.withPropertyValues("spring.profiles.active=dev")
                .run(context -> assertThat(context).doesNotHaveBean(DevSeedInitializer.class));

        contextRunner.withPropertyValues("spring.profiles.active=dev", "app.dev-seed.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(DevSeedInitializer.class));

        contextRunner.withPropertyValues("spring.profiles.active=dev", "app.dev-seed.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DevSeedInitializer.class));
    }

    @Test
    void failsClosedWhenCredentialIsBlank() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var seeder = new DevSeedInitializer(jdbc, new BCryptPasswordEncoder(), "   ");

        assertThrows(IllegalStateException.class, () -> seeder.run(new DefaultApplicationArguments()));
        verifyNoInteractions(jdbc);
    }

    @Test
    void runsIdempotentOnConflictSqlAcrossRepeatedInvocations() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var seeder = new DevSeedInitializer(jdbc, new BCryptPasswordEncoder(), "ephemeral-test-val");

        seeder.run(new DefaultApplicationArguments());
        seeder.run(new DefaultApplicationArguments());

        verify(jdbc, times(8)).update(
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyInt(),
                anyString());
    }
}
