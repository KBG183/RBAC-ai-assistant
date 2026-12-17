package com.enterprise.assistant.personal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class PersonalWorkRepositoryTest {

    @Test
    @SuppressWarnings("unchecked")
    void findPayrollByUserAndMonthBindsPrincipalUserIdAndMonth() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of());
        PersonalWorkRepository repo = new PersonalWorkRepository(jdbc);

        assertThat(repo.findPayrollByUserAndMonth(42L, "2026-12")).isEmpty();

        ArgumentCaptor<Map<String, Object>> paramsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(jdbc).query(anyString(), paramsCaptor.capture(), any(RowMapper.class));
        assertThat(paramsCaptor.getValue())
                .containsEntry("userId", 42L)
                .containsEntry("payMonth", "2026-12");
    }

    @Test
    void findPayrollByUserAndMonthRejectsInvalidInputs() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        PersonalWorkRepository repo = new PersonalWorkRepository(jdbc);

        assertThatThrownBy(() -> repo.findPayrollByUserAndMonth(0L, "2026-12"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.findPayrollByUserAndMonth(1L, "2026-13"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.findPayrollByUserAndMonth(1L, "2026/12"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findRecentPayrollsByUserClampsLimitBounds() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of());
        PersonalWorkRepository repo = new PersonalWorkRepository(jdbc);

        repo.findRecentPayrollsByUser(7L, 100);

        ArgumentCaptor<Map<String, Object>> paramsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(jdbc).query(anyString(), paramsCaptor.capture(), any(RowMapper.class));
        assertThat(paramsCaptor.getValue())
                .containsEntry("userId", 7L)
                .containsEntry("limit", 24);
    }

    @Test
    @SuppressWarnings("unchecked")
    void deductLeaveDaysNormalizesScaleTwoAndBindsUserId() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of());
        PersonalWorkRepository repo = new PersonalWorkRepository(jdbc);

        assertThat(repo.deductLeaveDays(9L, 2026, new BigDecimal("1.5"))).isEmpty();

        ArgumentCaptor<MapSqlParameterSource> captor = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).query(anyString(), captor.capture(), any(RowMapper.class));
        assertThat(captor.getValue().getValue("userId")).isEqualTo(9L);
        assertThat(captor.getValue().getValue("leaveYear")).isEqualTo(2026);
        assertThat(captor.getValue().getValue("days")).isEqualTo(new BigDecimal("1.50"));
    }

    @Test
    void deductLeaveDaysRejectsNonPositiveAndExcessivePrecision() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        PersonalWorkRepository repo = new PersonalWorkRepository(jdbc);

        assertThatThrownBy(() -> repo.deductLeaveDays(1L, 2026, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.deductLeaveDays(1L, 2026, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.deductLeaveDays(1L, 2026, new BigDecimal("-1.00")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.deductLeaveDays(1L, 2026, new BigDecimal("0.001")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repo.deductLeaveDays(1L, 1999, new BigDecimal("1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
