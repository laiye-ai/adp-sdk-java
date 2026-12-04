package com.laiye.adp;

/** The operations exposed by the server SDK. The grouped methods are shortcuts for these. */
public enum AdpOperation {
    DOCUMENTS_EXTRACT("POST", "/app/doc/extract"),
    DOCUMENTS_SUBMIT_EXTRACT("POST", "/app/doc/extract/create/task"),
    DOCUMENTS_QUERY_EXTRACT("GET", "/app/doc/extract/query/task/{task_id}"),
    DOCUMENTS_PARSE("POST", "/app/doc/recognize"),
    DOCUMENTS_SUBMIT_PARSE("POST", "/app/doc/recognize/create/task"),
    DOCUMENTS_QUERY_PARSE("GET", "/app/doc/recognize/query/task/{task_id}"),
    DOCUMENTS_EXTRACT_DIRECT("POST", "/app/doc/extract/direct-fast"),
    DOCUMENTS_CONVERT("POST", "/doc/convert"),
    DOCUMENTS_SUBMIT_CONVERT("POST", "/doc/convert/create/task"),
    DOCUMENTS_QUERY_CONVERT("GET", "/doc/convert/query/task/{task_id}"),
    DOCUMENTS_QUERY_ROUTED_EXTRACT("GET", "/app/doc/extract/routed/query/task/{task_id}"),
    DOCUMENTS_SUBMIT_ROUTED_EXTRACT("POST", "/app/doc/extract/routed/create/task"),
    DOCUMENTS_ROUTED_EXTRACT("POST", "/app/doc/extract/routed"),
    DOCUMENTS_QUERY_CLASSIFICATION("GET", "/app/doc/classify/query/task/{task_id}"),
    DOCUMENTS_SUBMIT_CLASSIFICATION("POST", "/app/doc/classify/create/task"),
    DOCUMENTS_CLASSIFY("POST", "/app/doc/classify"),
    DOCUMENTS_VERIFY_INVOICE("POST", "/app/invoice/verify"),
    APPLICATIONS_LIST("GET", "/app-list"),
    APPLICATIONS_LIST_TEMPLATES("GET", "/app-manage/templates"),
    APPLICATIONS_CREATE("POST", "/app-manage/create"),
    APPLICATIONS_DELETE("POST", "/app-manage/delete"),
    APPLICATIONS_UPDATE("POST", "/app-manage/update"),
    APPLICATIONS_GET_CONFIG("POST", "/app-manage/config"),
    APPLICATIONS_DELETE_VERSION("POST", "/app-manage/version/delete"),
    APPLICATIONS_GENERATE_FIELDS("POST", "/app-manage/field-config/generate"),
    APPLICATIONS_PUBLISH_VERSION("POST", "/app-manage/version/publish"),
    WEBHOOKS_LIST_EVENTS("GET", "/webhook/events"),
    WEBHOOKS_CREATE("POST", "/webhook/create"),
    WEBHOOKS_LIST("GET", "/webhook/list"),
    WEBHOOKS_UPDATE("POST", "/webhook/update"),
    WEBHOOKS_DELETE("POST", "/webhook/delete"),
    WEBHOOKS_QUERY_LOGS("POST", "/webhook/logs"),
    ACCOUNT_GET_PAYMENT("GET", "/user/payment"),
    FILES_UPLOAD("POST", "/open/agentic_engine/laiye/files/upload"),
    COLLABORATION_GET_TASK("GET", "/collaboration/task/{task_id}"),
    COLLABORATION_SUBMIT_RESULT("POST", "/collaboration/result/update");

    private final String method;
    private final String path;

    AdpOperation(String method, String path) {
        this.method = method;
        this.path = path;
    }

    public String method() {
        return method;
    }

    public String path() {
        return path;
    }
}
