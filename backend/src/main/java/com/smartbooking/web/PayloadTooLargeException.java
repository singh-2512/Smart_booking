package com.smartbooking.web;

import java.io.IOException;

/**
 * Thrown while reading a request body that exceeds the configured limit. An
 * {@link IOException} so it travels through JSON parsers unchanged; the handler finds it
 * in the cause chain and answers 413.
 */
public class PayloadTooLargeException extends IOException {

    public PayloadTooLargeException(long limitBytes) {
        super("Request body exceeds " + limitBytes + " bytes");
    }
}
