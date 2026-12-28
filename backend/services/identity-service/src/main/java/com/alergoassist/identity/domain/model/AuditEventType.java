
package com.alergoassist.identity.domain.model;

public enum AuditEventType {
    LOGIN_SUCCESS,
    LOGIN_FAILED,
    LOGOUT,
    LOGOUT_ALL,
    TOKEN_REFRESHED,
    USER_CREATED,
    USER_UPDATED,
    USER_ACTIVATED,
    USER_DEACTIVATED,
    ROLE_ASSIGNED,
    ROLE_REMOVED,
    PASSWORD_CHANGED,
    SESSION_REVOKED,
    ACCESS_DENIED
}
