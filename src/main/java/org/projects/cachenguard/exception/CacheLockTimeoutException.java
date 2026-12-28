package org.projects.cachenguard.exception;

public class CacheLockTimeoutException extends RuntimeException {
    public CacheLockTimeoutException(Long id) {
        super("Could not acquire product cache lock for id " + id);
    }
}
