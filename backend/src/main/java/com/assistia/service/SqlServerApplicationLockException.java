package com.assistia.service;

public final class SqlServerApplicationLockException extends RuntimeException {
    private final int returnCode;

    public SqlServerApplicationLockException(int returnCode) {
        super("SQL Server application lock request failed with return code " + returnCode + ".");
        this.returnCode = returnCode;
    }

    public int returnCode() {
        return returnCode;
    }
}
