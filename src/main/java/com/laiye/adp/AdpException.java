package com.laiye.adp;

import com.fasterxml.jackson.databind.JsonNode;

/** An HTTP or business error returned by ADP. */
public final class AdpException extends RuntimeException {
    private final int statusCode;
    private final String responseBody;
    private final JsonNode response;
    private final String requestId;
    private final String retryAfter;

    AdpException(String message, int statusCode, String responseBody, JsonNode response,
                 String requestId, String retryAfter) {
        super(message);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
        this.response = response;
        this.requestId = requestId;
        this.retryAfter = retryAfter;
    }

    public int statusCode() { return statusCode; }
    public String responseBody() { return responseBody; }
    public JsonNode response() { return response; }
    public String requestId() { return requestId; }
    public String retryAfter() { return retryAfter; }
}
