package com.haozgpt.mybatis.type;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

public final class JsonbStringTypeHandler extends BaseTypeHandler<String> {

    /**
     * 将 JSON 字符串按 PostgreSQL OTHER 类型写入 JSONB 字段。
     *
     * @param statement 预编译语句
     * @param parameterIndex 参数位置
     * @param parameter JSON 字符串
     * @param jdbcType JDBC 类型
     * @throws SQLException 数据库写入失败
     */
    @Override
    public void setNonNullParameter(
            PreparedStatement statement,
            int parameterIndex,
            String parameter,
            JdbcType jdbcType) throws SQLException {
        statement.setObject(parameterIndex, parameter, Types.OTHER);
    }

    /**
     * 按列名读取 JSONB 字符串。
     *
     * @param resultSet 查询结果
     * @param columnName 列名
     * @return JSON 字符串
     * @throws SQLException 数据库读取失败
     */
    @Override
    public String getNullableResult(ResultSet resultSet, String columnName) throws SQLException {
        return resultSet.getString(columnName);
    }

    /**
     * 按列位置读取 JSONB 字符串。
     *
     * @param resultSet 查询结果
     * @param columnIndex 列位置
     * @return JSON 字符串
     * @throws SQLException 数据库读取失败
     */
    @Override
    public String getNullableResult(ResultSet resultSet, int columnIndex) throws SQLException {
        return resultSet.getString(columnIndex);
    }

    /**
     * 从存储过程结果读取 JSONB 字符串。
     *
     * @param statement 存储过程语句
     * @param columnIndex 列位置
     * @return JSON 字符串
     * @throws SQLException 数据库读取失败
     */
    @Override
    public String getNullableResult(CallableStatement statement, int columnIndex)
            throws SQLException {
        return statement.getString(columnIndex);
    }
}
