package com.laiye.adp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Array;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class AdpClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(180);
    private static final String USER_AGENT = "Laiye-ADP-Java/" + Objects.requireNonNullElse(
            AdpClient.class.getPackage().getImplementationVersion(), "dev");
    private static final URI CHINA = URI.create("https://adp.laiye.com");
    private static final URI GLOBAL = URI.create("https://adp-global.laiye.com");

    private final HttpClient http;
    private final URI baseUrl;
    private final String apiKey;
    private final String apiPrefix;
    private final Duration timeout;

    private final Documents documents = new Documents();
    private final Applications applications = new Applications();
    private final Webhooks webhooks = new Webhooks();
    private final Account account = new Account();
    private final Files files = new Files();
    private final Collaboration collaboration = new Collaboration();

    public AdpClient() {
        this(null);
    }

    public AdpClient(String apiKey) {
        this(apiKey, null, null, null, DEFAULT_TIMEOUT);
    }

    public AdpClient(String apiKey, String region, String tenant, URI baseUrl, Duration timeout) {
        this.apiKey = nonBlank(apiKey, System.getenv("ADP_API_KEY"));
        if (this.apiKey == null) {
            throw new IllegalArgumentException("Set ADP_API_KEY or supply the API key to AdpClient");
        }
        String selectedRegion = nonBlank(region, System.getenv("ADP_REGION"), "cn").toLowerCase(Locale.ROOT);
        URI regionalUrl = switch (selectedRegion) {
            case "cn" -> CHINA;
            case "global" -> GLOBAL;
            default -> throw new IllegalArgumentException("Region must be cn or global");
        };
        this.baseUrl = validateBaseUrl(baseUrl == null ? regionalUrl : baseUrl);
        String selectedTenant = nonBlank(tenant, System.getenv("ADP_TENANT"), "laiye");
        if (!selectedTenant.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Tenant must contain only letters, digits, underscores or hyphens");
        }
        this.apiPrefix = "/open/agentic_doc_processor/" + selectedTenant + "/v1";
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("Timeout must be positive");
        }
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public Documents documents() { return documents; }
    public Applications applications() { return applications; }
    public Webhooks webhooks() { return webhooks; }
    public Account account() { return account; }
    public Files files() { return files; }
    public Collaboration collaboration() { return collaboration; }

    /** Use a grouped method or pass a documented operation along with its wire parameters. */
    public JsonNode execute(AdpOperation operation, Object request, Map<String, ?> query, String taskId) {
        HttpRequest httpRequest = buildRequest(operation, request, query, taskId);
        try {
            return decode(operation, http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
        } catch (IOException exception) {
            throw new UncheckedIOException("ADP transport error", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ADP request interrupted", exception);
        }
    }

    public CompletableFuture<JsonNode> executeAsync(AdpOperation operation, Object request, Map<String, ?> query,
                                                    String taskId) {
        return http.sendAsync(buildRequest(operation, request, query, taskId),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> decode(operation, response));
    }

    private HttpRequest buildRequest(AdpOperation operation, Object request, Map<String, ?> query, String taskId) {
        String path = Objects.requireNonNull(operation, "operation").path();
        if (path.contains("{task_id}")) {
            if (taskId == null || taskId.isBlank() || taskId.equals(".") || taskId.equals("..")) {
                throw new IllegalArgumentException("Task ID is required");
            }
            path = path.replace("{task_id}", encode(taskId));
        } else if (taskId != null) {
            throw new IllegalArgumentException("This operation has no task ID");
        }
        boolean fileUpload = operation == AdpOperation.FILES_UPLOAD;
        String prefix = fileUpload ? "" : apiPrefix;
        URI uri = baseUrl.resolve(prefix + path + encodeQuery(query));
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("X-API-KEY", apiKey);
        if (fileUpload) {
            if (!(request instanceof UploadFileRequest upload)) {
                throw new IllegalArgumentException("File upload requires an UploadFileRequest");
            }
            return buildUploadRequest(builder, upload);
        }
        if ("POST".equals(operation.method())) {
            try {
                String body = JSON.writeValueAsString(Objects.requireNonNull(request, "request"));
                builder.header("Content-Type", "application/json");
                return builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            } catch (JsonProcessingException exception) {
                throw new IllegalArgumentException("Request cannot be serialized as JSON", exception);
            }
        }
        if (request != null) {
            throw new IllegalArgumentException("GET operations use query parameters");
        }
        return builder.GET().build();
    }

    private static HttpRequest buildUploadRequest(HttpRequest.Builder builder, UploadFileRequest upload) {
        Path file = upload.file();
        if (!java.nio.file.Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Upload path must point to a regular file");
        }
        String filename = file.getFileName().toString().replace("\\", "\\\\").replace("\"", "\\\"");
        String boundary = "adp-" + UUID.randomUUID();
        try {
            String mimeType = java.nio.file.Files.probeContentType(file);
            String header = formField(boundary, "application_id", upload.applicationId())
                    + formField(boundary, "sharing_scope", upload.sharingScope())
                    + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"chunk\"; filename=\""
                    + filename + "\"\r\nContent-Type: " + (mimeType == null ? "application/octet-stream" : mimeType)
                    + "\r\n\r\n";
            return builder.header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.concat(
                            HttpRequest.BodyPublishers.ofString(header),
                            HttpRequest.BodyPublishers.ofFile(file),
                            HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")))
                    .build();
        } catch (IOException exception) {
            throw new UncheckedIOException("Cannot open file for ADP upload", exception);
        }
    }

    private static String formField(String boundary, String name, String value) {
        if (value == null) {
            return "";
        }
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
    }

    private static JsonNode decode(AdpOperation operation, HttpResponse<String> httpResponse) {
        int status = httpResponse.statusCode();
        JsonNode json;
        try {
            json = JSON.readTree(httpResponse.body());
        } catch (JsonProcessingException exception) {
            throw error("ADP returned a non-JSON response", httpResponse, null);
        }
        if (status < 200 || status >= 300) {
            throw error("ADP HTTP error " + status, httpResponse, json);
        }
        if (json == null || !json.isObject()) {
            throw error("ADP returned an invalid response", httpResponse, json);
        }
        JsonNode error = json.get("error");
        JsonNode code = json.get("code");
        boolean success = code != null && ("success".equals(code.textValue())
                || (code.isIntegralNumber() && code.asLong() == 200));
        if ((error != null && !error.isNull()) || (!success
                && (operation != AdpOperation.ACCOUNT_GET_PAYMENT || code != null))) {
            throw error("ADP rejected the operation", httpResponse, json);
        }
        return json;
    }

    private static AdpException error(String message, HttpResponse<String> httpResponse, JsonNode response) {
        var headers = httpResponse.headers();
        return new AdpException(message, httpResponse.statusCode(), httpResponse.body(), response,
                headers.firstValue("X-Request-ID").orElse(null), headers.firstValue("Retry-After").orElse(null));
    }

    private static URI validateBaseUrl(URI url) {
        String host = url.getHost();
        boolean local = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        boolean pathIsRoot = url.getPath() == null || url.getPath().isEmpty() || "/".equals(url.getPath());
        if (host == null || !("https".equalsIgnoreCase(url.getScheme())
                || (local && "http".equalsIgnoreCase(url.getScheme())))
                || url.getUserInfo() != null || url.getQuery() != null || url.getFragment() != null || !pathIsRoot) {
            throw new IllegalArgumentException("Use an HTTPS origin or a loopback HTTP origin");
        }
        return url;
    }

    private static String nonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeQuery(Map<String, ?> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        List<String> pairs = new ArrayList<>();
        query.forEach((name, value) -> {
            String key = encode(name);
            if (value instanceof Iterable<?> values) {
                values.forEach(item -> addPair(pairs, key, item));
            } else if (value != null && value.getClass().isArray()) {
                for (int i = 0; i < Array.getLength(value); i++) {
                    addPair(pairs, key, Array.get(value, i));
                }
            } else {
                addPair(pairs, key, value);
            }
        });
        return pairs.isEmpty() ? "" : "?" + String.join("&", pairs);
    }

    private static void addPair(List<String> pairs, String key, Object value) {
        if (value != null) {
            pairs.add(key + "=" + encode(String.valueOf(value)));
        }
    }

    public final class Documents {
        private Documents() {}

        public JsonNode extract(Object request) {
            return execute(AdpOperation.DOCUMENTS_EXTRACT, request, null, null);
        }

        public JsonNode submitExtract(Object request) {
            return execute(AdpOperation.DOCUMENTS_SUBMIT_EXTRACT, request, null, null);
        }

        public JsonNode queryExtract(String taskId) {
            return execute(AdpOperation.DOCUMENTS_QUERY_EXTRACT, null, null, taskId);
        }

        public JsonNode parse(Object request) {
            return execute(AdpOperation.DOCUMENTS_PARSE, request, null, null);
        }

        public JsonNode submitParse(Object request) {
            return execute(AdpOperation.DOCUMENTS_SUBMIT_PARSE, request, null, null);
        }

        public JsonNode queryParse(String taskId) {
            return execute(AdpOperation.DOCUMENTS_QUERY_PARSE, null, null, taskId);
        }

        public JsonNode extractDirect(Object request) {
            return execute(AdpOperation.DOCUMENTS_EXTRACT_DIRECT, request, null, null);
        }

        public JsonNode convert(Object request) {
            return execute(AdpOperation.DOCUMENTS_CONVERT, request, null, null);
        }

        public JsonNode submitConvert(Object request) {
            return execute(AdpOperation.DOCUMENTS_SUBMIT_CONVERT, request, null, null);
        }

        public JsonNode queryConvert(String taskId) {
            return execute(AdpOperation.DOCUMENTS_QUERY_CONVERT, null, null, taskId);
        }

        public JsonNode queryRoutedExtract(String taskId) {
            return execute(AdpOperation.DOCUMENTS_QUERY_ROUTED_EXTRACT, null, null, taskId);
        }

        public JsonNode submitRoutedExtract(Object request) {
            return execute(AdpOperation.DOCUMENTS_SUBMIT_ROUTED_EXTRACT, request, null, null);
        }

        public JsonNode routedExtract(Object request) {
            return execute(AdpOperation.DOCUMENTS_ROUTED_EXTRACT, request, null, null);
        }

        public JsonNode queryClassification(String taskId) {
            return execute(AdpOperation.DOCUMENTS_QUERY_CLASSIFICATION, null, null, taskId);
        }

        public JsonNode submitClassification(Object request) {
            return execute(AdpOperation.DOCUMENTS_SUBMIT_CLASSIFICATION, request, null, null);
        }

        public JsonNode classify(Object request) {
            return execute(AdpOperation.DOCUMENTS_CLASSIFY, request, null, null);
        }

        public JsonNode verifyInvoice(Object request) {
            return execute(AdpOperation.DOCUMENTS_VERIFY_INVOICE, request, null, null);
        }
    }

    public final class Applications {
        private Applications() {}

        public JsonNode list(Map<String, ?> query) {
            return execute(AdpOperation.APPLICATIONS_LIST, null, query, null);
        }

        public JsonNode list() {
            return list(Map.of());
        }

        public JsonNode listTemplates(Map<String, ?> query) {
            return execute(AdpOperation.APPLICATIONS_LIST_TEMPLATES, null, query, null);
        }

        public JsonNode listTemplates() {
            return listTemplates(Map.of());
        }

        public JsonNode create(Object request) {
            return execute(AdpOperation.APPLICATIONS_CREATE, request, null, null);
        }

        public JsonNode delete(Object request) {
            return execute(AdpOperation.APPLICATIONS_DELETE, request, null, null);
        }

        public JsonNode update(Object request) {
            return execute(AdpOperation.APPLICATIONS_UPDATE, request, null, null);
        }

        public JsonNode getConfig(Object request) {
            return execute(AdpOperation.APPLICATIONS_GET_CONFIG, request, null, null);
        }

        public JsonNode deleteVersion(Object request) {
            return execute(AdpOperation.APPLICATIONS_DELETE_VERSION, request, null, null);
        }

        public JsonNode generateFields(Object request) {
            return execute(AdpOperation.APPLICATIONS_GENERATE_FIELDS, request, null, null);
        }

        public JsonNode publishVersion(Object request) {
            return execute(AdpOperation.APPLICATIONS_PUBLISH_VERSION, request, null, null);
        }
    }

    public final class Webhooks {
        private Webhooks() {}

        public JsonNode listEvents(Map<String, ?> query) {
            return execute(AdpOperation.WEBHOOKS_LIST_EVENTS, null, query, null);
        }

        public JsonNode listEvents() {
            return listEvents(Map.of());
        }

        public JsonNode create(Object request) {
            return execute(AdpOperation.WEBHOOKS_CREATE, request, null, null);
        }

        public JsonNode list(Map<String, ?> query) {
            return execute(AdpOperation.WEBHOOKS_LIST, null, query, null);
        }

        public JsonNode list() {
            return list(Map.of());
        }

        public JsonNode update(Object request) {
            return execute(AdpOperation.WEBHOOKS_UPDATE, request, null, null);
        }

        public JsonNode delete(Object request) {
            return execute(AdpOperation.WEBHOOKS_DELETE, request, null, null);
        }

        public JsonNode queryLogs(Object request) {
            return execute(AdpOperation.WEBHOOKS_QUERY_LOGS, request, null, null);
        }
    }

    public final class Account {
        private Account() {}

        public JsonNode getPayment() {
            return execute(AdpOperation.ACCOUNT_GET_PAYMENT, null, null, null);
        }
    }

    public final class Collaboration {
        private Collaboration() {}

        public JsonNode getTask(String taskId) {
            return execute(AdpOperation.COLLABORATION_GET_TASK, null, null, taskId);
        }

        public JsonNode submitResult(Object request) {
            return execute(AdpOperation.COLLABORATION_SUBMIT_RESULT, request, null, null);
        }
    }

    public final class Files {
        private Files() {}

        public JsonNode upload(Path file) {
            return upload(file, null, null);
        }

        public JsonNode upload(Path file, String applicationId, String sharingScope) {
            return execute(AdpOperation.FILES_UPLOAD, new UploadFileRequest(file, applicationId, sharingScope),
                    null, null);
        }
    }

    public record UploadFileRequest(Path file, String applicationId, String sharingScope) {
        public UploadFileRequest(Path file) {
            this(file, null, null);
        }

        public UploadFileRequest {
            Objects.requireNonNull(file, "file");
            if (file.getFileName() == null || file.getFileName().toString().chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Upload path must have a valid file name");
            }
            if (sharingScope != null && !"user".equals(sharingScope) && !"application".equals(sharingScope)) {
                throw new IllegalArgumentException("Sharing scope must be user or application");
            }
        }
    }
}
