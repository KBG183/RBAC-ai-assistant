package com.enterprise.assistant.personal;

/**
 * Thrown when a requested personal payroll or leave record does not exist for the authenticated user.
 */
public class PersonalRecordNotFoundException extends RuntimeException {

    public PersonalRecordNotFoundException(String message) {
        super(message);
    }
}
