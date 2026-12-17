package com.lineless.auth_service.exception;

public class InvalidManagedRoleException extends RuntimeException {
    public InvalidManagedRoleException() { super("Only privileged roles can be managed."); }
}
