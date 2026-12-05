package com.assistia.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.function.Supplier;

@Component
public final class SqlServerIdempotencyLock {
    private static final Logger logger = LoggerFactory.getLogger(SqlServerIdempotencyLock.class);
    private static final int LOCK_TIMEOUT_MILLIS = 1_000;
    private static final String ACQUIRE_LOCK_SQL = """
            DECLARE @result int;
            EXEC @result = sys.sp_getapplock
                @Resource = ?,
                @LockMode = 'Exclusive',
                @LockOwner = 'Session',
                @LockTimeout = ?;
            SELECT @result;
            """;
    private static final String RELEASE_LOCK_SQL = """
            DECLARE @result int;
            EXEC @result = sys.sp_releaseapplock
                @Resource = ?,
                @LockOwner = 'Session';
            SELECT @result;
            """;

    private final DataSourceProperties dataSourceProperties;

    public SqlServerIdempotencyLock(DataSourceProperties dataSourceProperties) {
        this.dataSourceProperties = dataSourceProperties;
    }

    public <T> T withLock(Long ticketId, String idempotencyKey, Supplier<T> operation) {
        Connection connection;
        try {
            connection = DriverManager.getConnection(
                    dataSourceProperties.determineUrl(),
                    dataSourceProperties.determineUsername(),
                    dataSourceProperties.determinePassword());
        } catch (SQLException exception) {
            logger.error(
                    "Could not open SQL Server application-lock connection for ticketId={} (SQL state={}, vendor code={}).",
                    ticketId,
                    exception.getSQLState(),
                    exception.getErrorCode());
            throw new DataAccessResourceFailureException(
                    "Could not open a dedicated SQL Server application-lock connection.", exception);
        }

        try (connection) {
            return executeWithLock(connection, ticketId, idempotencyKey, operation);
        } catch (SQLException exception) {
            throw new DataAccessResourceFailureException(
                    "The dedicated SQL Server application-lock connection failed.", exception);
        }
    }

    private <T> T executeWithLock(
            Connection connection,
            Long ticketId,
            String idempotencyKey,
            Supplier<T> operation) {
        String resource = resource(ticketId, idempotencyKey);
        boolean acquired = false;
        Throwable operationFailure = null;
        try {
            int returnCode = acquire(connection, resource);
            if (returnCode < 0) {
                throw new SqlServerApplicationLockException(returnCode);
            }
            acquired = true;
            return operation.get();
        } catch (SQLException exception) {
            logger.error(
                    "SQL Server application-lock acquisition failed for ticketId={} (SQL state={}, vendor code={}).",
                    ticketId,
                    exception.getSQLState(),
                    exception.getErrorCode());
            DataAccessResourceFailureException failure = new DataAccessResourceFailureException(
                    "Could not acquire the SQL Server application lock.", exception);
            operationFailure = failure;
            throw failure;
        } catch (RuntimeException | Error exception) {
            operationFailure = exception;
            throw exception;
        } finally {
            if (acquired) {
                try {
                    int releaseCode = release(connection, resource);
                    if (releaseCode < 0) {
                        throw new SQLException(
                                "sp_releaseapplock returned a failure code.", "HY000", releaseCode);
                    }
                } catch (SQLException exception) {
                    logger.error(
                            "Failed to release SQL Server application lock for ticketId={} (SQL state={}, vendor code={}).",
                            ticketId,
                            exception.getSQLState(),
                            exception.getErrorCode());
                    DataAccessResourceFailureException releaseFailure =
                            new DataAccessResourceFailureException(
                                    "Could not release the SQL Server application lock.", exception);
                    abort(connection, ticketId, releaseFailure);
                    if (operationFailure != null) {
                        operationFailure.addSuppressed(releaseFailure);
                    } else {
                        throw releaseFailure;
                    }
                }
            }
        }
    }

    private int acquire(Connection connection, String resource) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(ACQUIRE_LOCK_SQL)) {
            statement.setString(1, resource);
            statement.setInt(2, LOCK_TIMEOUT_MILLIS);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("sp_getapplock returned no result.");
                }
                return result.getInt(1);
            }
        }
    }

    private int release(Connection connection, String resource) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(RELEASE_LOCK_SQL)) {
            statement.setString(1, resource);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("sp_releaseapplock returned no result.");
                }
                return result.getInt(1);
            }
        }
    }

    private void abort(
            Connection connection,
            Long ticketId,
            DataAccessResourceFailureException releaseFailure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException abortFailure) {
            releaseFailure.addSuppressed(abortFailure);
            logger.error("Failed to abort SQL Server application-lock connection for ticketId={}.", ticketId);
        }
    }

    private String resource(Long ticketId, String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(idempotencyKey.getBytes(StandardCharsets.UTF_8));
            return "assistia:integration:ticket:" + ticketId + ":"
                    + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
