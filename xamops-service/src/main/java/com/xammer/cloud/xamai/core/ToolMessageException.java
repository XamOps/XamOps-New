package com.xammer.cloud.xamai.core;

/**
 * A tool failure whose message was written for the user (for example "the tab's data did not load within 45 s").
 * {@link XamAiService} passes this message, and an {@link IllegalArgumentException}'s, to the model as is; any other
 * exception is logged and replaced by a short, generic reason, so SDK or database error text never reaches an answer.
 */
public class ToolMessageException extends RuntimeException {

    public ToolMessageException(String message) {
        super(message);
    }
}
