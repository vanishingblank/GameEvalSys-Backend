package com.eval.gameeval.mapper.type;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

public class RubricLevelsTypeHandler extends BaseTypeHandler<List<RubricLevel>> {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<RubricLevel>> LEVELS = new TypeReference<>() {};

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, List<RubricLevel> levels, JdbcType jdbcType)
            throws SQLException {
        try {
            statement.setString(index, MAPPER.writeValueAsString(levels));
        } catch (JsonProcessingException exception) {
            throw new SQLException("评分分档序列化失败", exception);
        }
    }

    @Override
    public List<RubricLevel> getNullableResult(ResultSet result, String columnName) throws SQLException {
        return read(result.getString(columnName));
    }

    @Override
    public List<RubricLevel> getNullableResult(ResultSet result, int columnIndex) throws SQLException {
        return read(result.getString(columnIndex));
    }

    @Override
    public List<RubricLevel> getNullableResult(CallableStatement statement, int columnIndex) throws SQLException {
        return read(statement.getString(columnIndex));
    }

    private List<RubricLevel> read(String json) throws SQLException {
        if (json == null) {
            return null;
        }
        try {
            return MAPPER.readValue(json, LEVELS);
        } catch (JsonProcessingException exception) {
            throw new SQLException("评分分档反序列化失败", exception);
        }
    }
}
