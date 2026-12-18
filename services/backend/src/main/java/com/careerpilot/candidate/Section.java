package com.careerpilot.candidate;

import static java.util.stream.Collectors.joining;

import com.careerpilot.common.error.ErrorCode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

/**
 * How one section of the profile is stored, such as the skills: its table, the columns that the candidate writes
 * and how a row becomes an answer. {@link SectionService} does the same for every section with it. The five
 * sections are in {@link Sections}.
 *
 * @param <I> what the candidate sends
 * @param <O> what the API answers
 * @param plural the section's name in messages, such as "skills"
 * @param table the table in the schema {@code cp}
 * @param limit the most rows that one profile may have
 * @param order how a list is sorted. It ends with {@code id}, so the order is the same each time
 * @param columns each column that the candidate writes, with its value from the request
 * @param reader reads a row of {@code id}, the columns, {@code origin} and {@code fact_status}
 * @param duplicate when a row is the same as the request, such as a skill with the same name, or {@code null}
 */
record Section<I, O>(
        String plural,
        String table,
        int limit,
        String order,
        Map<String, Function<I, Object>> columns,
        RowMapper<O> reader,
        Duplicate duplicate) {

    /**
     * @param condition SQL that is true for a row that is the same as the request. It may use the columns as
     *     parameters, such as {@code :skill_name}
     * @param error the answer to a duplicate
     */
    record Duplicate(String condition, ErrorCode error) {
    }

    String select() {
        return "SELECT id, " + String.join(", ", columns.keySet()) + ", origin, fact_status FROM cp." + table;
    }

    /** A row that the candidate typed is confirmed: they gave the fact themselves. */
    String insert() {
        return "INSERT INTO cp.%s (workspace_id, profile_id, origin, fact_status, %s) VALUES (:workspace, :profile, 'USER', 'CONFIRMED', %s) RETURNING id"
                .formatted(table, String.join(", ", columns.keySet()),
                        columns.keySet().stream().map(column -> ":" + column).collect(joining(", ")));
    }

    /** A fact that the candidate changes is confirmed, also one that was read from a resume. */
    String update() {
        return "UPDATE cp.%s SET %s, fact_status = 'CONFIRMED' WHERE id = :id AND profile_id = :profile"
                .formatted(table, columns.keySet().stream().map(column -> column + " = :" + column).collect(joining(", ")));
    }

    /** Gives each column's parameter its value from the request. */
    StatementSpec bind(StatementSpec statement, I item) {
        StatementSpec bound = statement;
        for (Map.Entry<String, Function<I, Object>> column : columns.entrySet()) {
            bound = bound.param(column.getKey(), column.getValue().apply(item));
        }
        return bound;
    }

    /** Builds {@code columns} in the order they are written. */
    static final class Columns<I> {

        private final Map<String, Function<I, Object>> columns = new LinkedHashMap<>();

        Columns<I> put(String column, Function<I, Object> value) {
            columns.put(column, value);
            return this;
        }

        Map<String, Function<I, Object>> build() {
            return Collections.unmodifiableMap(columns);
        }
    }
}
