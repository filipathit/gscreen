package com.arts.calcengine.engine;

public final class CalculationExceptions {
    private CalculationExceptions() {
    }

    /** Maps to HTTP 400. */
    public static class InvalidRequestException extends RuntimeException {
        public InvalidRequestException(String message) {
            super(message);
        }
    }

    /** Maps to HTTP 422: no bitemporally valid price for a line. */
    public static class PriceNotFoundException extends RuntimeException {
        public PriceNotFoundException(String message) {
            super(message);
        }
    }
}
