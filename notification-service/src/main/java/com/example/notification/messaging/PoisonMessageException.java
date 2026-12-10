package com.example.notification.messaging;

/**
 * A message that can never be processed, for example text that is not valid JSON.
 * Retrying cannot help, so it goes straight to the dead-letter topic.
 */
public class PoisonMessageException extends RuntimeException {

    public PoisonMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
