package com.xammer.cloud.xamai.knowledge;

/** A knowledge API error with its HTTP status (400, 403, 404 or 409) and a message safe to show. */
public class KnowledgeException extends RuntimeException {

    private final int status;

    private KnowledgeException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }

    static KnowledgeException badRequest(String message) {
        return new KnowledgeException(400, message);
    }

    static KnowledgeException forbidden() {
        return new KnowledgeException(403, "You may not review this entry.");
    }

    static KnowledgeException notFound() {
        return new KnowledgeException(404, "Not found");
    }

    static KnowledgeException conflict(String message) {
        return new KnowledgeException(409, message);
    }
}
