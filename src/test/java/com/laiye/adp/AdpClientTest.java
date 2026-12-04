package com.laiye.adp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class AdpClientTest {
    private static final String PREFIX = "/open/agentic_doc_processor/test-tenant/v1";
    private static final String UPLOAD_PATH = "/open/agentic_engine/laiye/files/upload";
    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpServer server;
    private AdpClient client;
    private AtomicInteger requests;
    private final AtomicReference<UploadCapture> upload = new AtomicReference<>();
    private final AtomicInteger reviewSubmissions = new AtomicInteger();
    private volatile CountDownLatch reviewReadEntered;
    private volatile CountDownLatch reviewReadRelease;

    @BeforeEach
    void start() throws IOException {
        requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(PREFIX, this::reply);
        server.createContext(UPLOAD_PATH, this::replyToUpload);
        server.start();
        URI origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new AdpClient("local-smoke", "cn", "test-tenant", origin, Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void preservesRequestAndResponseContract() {
        assertEquals(36, AdpOperation.values().length);
        var list = client.applications().list(Map.of(
                "app_name", "开票 表单", "sort[]", List.of("app_name", "-updated_at"), "owner_only", true));
        assertTrue(list.path("data").path("list").isArray());
        var extraction = client.documents().extract(Map.of("app_id", "preset-1", "file_url", "https://example.com/doc.pdf"));
        assertTrue(extraction.path("data").path("accepted").asBoolean());
        assertEquals(10, client.account().getPayment().path("remaining_credits").asInt());

        AdpException error = assertThrows(AdpException.class,
                () -> client.applications().getConfig(Map.of("app_id", "missing")));
        assertEquals(200, error.statusCode());
        assertEquals("not_found", error.response().path("code").asText());
        assertEquals("smoke-req", error.requestId());
    }

    @Test
    void authorizesViewerBeforeQueryingAdp() throws IOException {
        var viewer = new ViewerHandler(client,
                (principal, ref) -> principal.equals("owner") && ref.id().equals("task-1"),
                ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "Sample"));
        var request = JSON.readTree("""
                {"version":1,"action":"viewer.result","ref":{"kind":"parse","id":"task-1"}}
                """);
        assertEquals(401, viewer.dispatch(request, null).status());
        assertEquals(404, viewer.dispatch(request, "other").status());
        assertEquals(0, requests.get());

        var result = viewer.dispatch(request, "owner");
        assertEquals(200, result.status());
        assertEquals(1, result.body().path("schemaVersion").asInt());
        assertEquals("Sample", result.body().path("pages").path(0).path("blocks").path(0).path("markdown").asText());
        assertEquals(1, requests.get());
    }

    @Test
    void pictureBlocksUseOnlyAuthorizedSameOriginHostAssets() throws IOException {
        AtomicInteger mappings = new AtomicInteger();
        var request = JSON.readTree("""
                {"version":1,"action":"viewer.result","ref":{"kind":"parse","id":"task-1"}}
                """);
        var viewer = new ViewerHandler(client, (principal, ref) -> principal.equals("owner"),
                ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "Sample"),
                (principal, ref, block) -> {
                    assertEquals("owner", principal);
                    assertEquals("task-1", ref.id());
                    assertEquals(1, block.page());
                    assertTrue(block.sourceUrl().startsWith("https://upstream.invalid/"));
                    mappings.incrementAndGet();
                    return block.index() == 1 ? "/images/task-1/picture-1" : "https://untrusted.invalid/image";
                });
        assertEquals(404, viewer.dispatch(request, "other").status());
        assertEquals(0, requests.get());
        assertEquals(0, mappings.get());
        var result = viewer.dispatch(request, "owner");
        assertEquals(200, result.status());
        assertEquals("image", result.body().at("/pages/0/blocks/1/kind").asText());
        assertTrue(result.body().at("/pages/0/blocks/1/id").isTextual());
        assertTrue(result.body().at("/pages/0/blocks/1/markdown").isTextual());
        assertTrue(result.body().at("/pages/0/blocks/1/sources").isArray());
        assertEquals("", result.body().at("/pages/0/blocks/1/markdown").asText());
        assertEquals("/images/task-1/picture-1", result.body().at("/pages/0/blocks/1/image/url").asText());
        assertTrue(result.body().at("/pages/0/blocks/2/image").isMissingNode());
        assertEquals("扫描件中的图片描述", result.body().at("/pages/0/blocks/3/markdown").asText());
        assertEquals("/images/task-1/picture-1", result.body().at("/pages/0/imageMap").path("https://upstream.invalid/private-image?x=1&y=2").asText());
        assertEquals(1, result.body().at("/pages/0/imageMap").size());
        assertTrue(result.body().at("/pages/1/imageMap").isMissingNode());
        assertFalse(result.body().at("/pages/0/blocks/1").toString().contains("upstream.invalid"));
        assertEquals(2, mappings.get());

        var oldConstructor = new ViewerHandler(client, (principal, ref) -> true,
                ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "Sample"));
        var noMapping = oldConstructor.dispatch(request, "owner");
        assertEquals("image", noMapping.body().at("/pages/0/blocks/1/kind").asText());
        assertTrue(noMapping.body().at("/pages/0/blocks/1/image").isMissingNode());
        assertTrue(noMapping.body().at("/pages/0/imageMap").isMissingNode());
        assertFalse(noMapping.body().at("/pages/0/blocks/1").toString().contains("upstream.invalid"));
        for (String invalid : List.of("//untrusted.invalid/image", "/\\untrusted.invalid", "/\nheader", "javascript:alert(1)")) {
            var reject = new ViewerHandler(client, (principal, ref) -> true,
                    ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "Sample"),
                    (principal, ref, block) -> invalid);
            assertTrue(reject.dispatch(request, "owner").body().at("/pages/0/blocks/1/image").isMissingNode());
        }
        var badSource = JSON.readTree("""
                {"doc_recognize_result":[{"page_num":1,"document_content":"![x](javascript:alert(1))",
                "document_details":[{"type":"Picture","text":"javascript:alert(1)"}]}]}
                """);
        var safeResult = ViewerResult.from("parse", badSource, null, block -> "/images/safe");
        assertTrue(safeResult.at("/pages/0/imageMap").isMissingNode());
    }

    @Test
    void rejectsRedirectsWithoutRepeatingRequest() {
        AdpException error = assertThrows(AdpException.class, () -> client.webhooks().listEvents());
        assertEquals(302, error.statusCode());
        assertEquals(1, requests.get());
    }

    @Test
    void getsAndSubmitsCollaborationTask() {
        assertEquals(2, client.collaboration().getTask("review-1").at("/data/task_state").asInt());
        var result = client.collaboration().submitResult(Map.of(
                "file_task_id", "review-1",
                "collaboration_result", List.of(Map.of(
                        "field_name", "invoice_number", "field_type", "string",
                        "field_values", List.of("INV-002")))));
        assertEquals(4, result.at("/data/file_status").asInt());
    }

    @Test
    void uploadsFileAsMultipartToTheEnginePath(@TempDir Path directory) throws IOException {
        byte[] content = {0, 13, 10, 42, (byte) 0xff};
        Path file = Files.write(directory.resolve("测试.pdf"), content);
        var result = client.files().upload(file);
        assertEquals("file-1", result.at("/data/id").asText());
        assertEquals("https://example.com/file-1.pdf", result.at("/data/download_url").asText());
        assertUpload(file, content, null, null);

        client.files().upload(file, "workflow-1", "application");
        assertUpload(file, content, "workflow-1", "application");

        var request = new AdpClient.UploadFileRequest(file, null, "user");
        client.executeAsync(AdpOperation.FILES_UPLOAD, request, null, null).join();
        assertUpload(file, content, null, "user");
    }

    private void assertUpload(Path file, byte[] content, String applicationId, String sharingScope) {
        UploadCapture request = upload.get();
        assertNotNull(request);
        assertEquals("POST", request.method());
        assertEquals(UPLOAD_PATH, request.path());
        assertEquals("local-smoke", request.apiKey());
        String prefix = "multipart/form-data; boundary=";
        assertTrue(request.contentType().startsWith(prefix));
        String boundary = request.contentType().substring(prefix.length());
        String multipart = new String(request.body(), StandardCharsets.ISO_8859_1);
        String utf8Multipart = new String(request.body(), StandardCharsets.UTF_8);
        assertTrue(multipart.startsWith("--" + boundary + "\r\n"));
        assertTrue(utf8Multipart.contains("name=\"chunk\"; filename=\"" + file.getFileName() + "\"\r\n"));
        assertOptionalPart(multipart, "application_id", applicationId);
        assertOptionalPart(multipart, "sharing_scope", sharingScope);
        int chunk = multipart.indexOf("name=\"chunk\"");
        int dataStart = multipart.indexOf("\r\n\r\n", chunk) + 4;
        int dataEnd = multipart.indexOf("\r\n--" + boundary + "--\r\n", dataStart);
        assertTrue(dataStart > chunk && dataEnd >= dataStart);
        assertArrayEquals(content, Arrays.copyOfRange(request.body(), dataStart, dataEnd));
    }

    private static void assertOptionalPart(String multipart, String name, String value) {
        String field = "name=\"" + name + "\"\r\n\r\n";
        if (value == null) {
            assertFalse(multipart.contains(field));
        } else {
            assertTrue(multipart.contains(field + value + "\r\n"));
        }
    }

    @Test
    void viewerKeepsCellIdsCoordinatesAndPageOnlySources() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> principal.equals("owner"),
                ref -> new ViewerHandler.Preview("/original.png", "image/png", "Sample", 1280, 720));
        var request = JSON.readTree("""
                {"version":1,"action":"viewer.result","ref":{"kind":"extract","id":"task-1"}}
                """);
        var reply = viewer.dispatch(request, "owner");
        assertEquals(200, reply.status());
        assertEquals(1280, reply.body().at("/pages/0/width").asInt());
        var row = reply.body().at("/fields/0/rows/0");
        assertFalse(row.path("id").asText().isBlank());
        assertEquals("ACME", row.at("/cells/0/values/0/text").asText());
        assertEquals(25, row.at("/cells/0/values/0/sources/0/points/0/0").asInt());
        assertEquals(2, row.at("/cells/0/values/0/sources/1/page").asInt());
        assertTrue(row.at("/cells/0/values/0/sources/1/points").isMissingNode());
    }

    @Test
    void reviewProtocolLoadsNormalizedDataAndEnforcesPermissions() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> "owner".equals(principal),
                ref -> new ViewerHandler.Preview("/original.png", "image/png", "invoice.png", 100, 100),
                null, (principal, ref) -> "owner".equals(principal),
                (principal, ref, task) -> new ViewerHandler.ReviewAssets(null, List.of(),
                        new ViewerHandler.NativePreview("spreadsheet", "/documents/review-1.xlsx", "invoice.xlsx")));
        var request = JSON.readTree("""
                {"version":1,"action":"review.get","ref":{"kind":"collaboration","id":"review-1"}}
                """);
        assertEquals(401, viewer.dispatch(request, null).status());
        assertEquals(404, viewer.dispatch(request, "other").status());
        assertEquals(0, requests.get());
        var result = viewer.dispatch(request, "owner");
        assertEquals(200, result.status());
        assertEquals("invoice_key", result.body().at("/task/fields/0/field_key").asText());
        if (System.getenv("ADP_REVIEW_VIEWER_OUTPUT") != null) java.nio.file.Files.writeString(java.nio.file.Path.of(System.getenv("ADP_REVIEW_VIEWER_OUTPUT")), result.body().path("viewer").toString());
        assertEquals("string", result.body().at("/task/fields/0/field_type").asText());
        assertEquals("table", result.body().at("/task/fields/1/field_type").asText());
        assertEquals("item_name", result.body().at("/task/fields/1/columns/0/field_name").asText());
        assertEquals("Pencil", result.body().at("/viewer/fields/1/rows/0/cells/0/values/0/text").asText());
        assertEquals("/documents/review-1.xlsx", result.body().at("/task/document_preview/url").asText());
        assertFalse(result.body().toString().contains("secret-token"));
        assertFalse(result.body().toString().contains("field_prompt"));
        assertEquals(2, requests.get());
    }

    @Test
    void reviewSubmissionRequiresSeparatePermissionAndMatchingPendingTask() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> true,
                ref -> null, null, (principal, ref) -> "reviewer".equals(principal), null);
        var request = JSON.readTree("""
                {"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"review-1"},
                 "result":{"file_task_id":"review-1","collaboration_result":[{"field_name":"invoice_number",
                   "field_type":"string","field_values":["INV-002"]}]}}
                """);
        assertEquals(403, viewer.dispatch(request, "reader").status());
        assertEquals(0, requests.get());
        var result = viewer.dispatch(request, "reviewer");
        assertEquals(200, result.status());
        assertEquals(4, result.body().at("/data/file_status").asInt());
        assertEquals(1, reviewSubmissions.get());
        ((com.fasterxml.jackson.databind.node.ObjectNode) request.path("result")).put("file_task_id", "other");
        assertEquals(400, viewer.dispatch(request, "reviewer").status());
        assertEquals(1, reviewSubmissions.get());
        ((com.fasterxml.jackson.databind.node.ObjectNode) request.path("result")).put("file_task_id", "review-1");
        ((com.fasterxml.jackson.databind.node.ObjectNode) request.at("/result/collaboration_result/0")).put("field_type", "date");
        assertEquals(400, viewer.dispatch(request, "reviewer").status());
        var emptyTable = JSON.readTree("""
                {"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"review-1"},
                 "result":{"file_task_id":"review-1","collaboration_result":[{"field_name":"items",
                   "field_type":"table","table_values":[]}]}}
                """);
        assertEquals(400, viewer.dispatch(emptyTable, "reviewer").status());
        assertEquals(1, reviewSubmissions.get());
        assertEquals(400, viewer.dispatch(JSON.readTree("""
                {"version":1,"action":"review.get","ref":{"kind":"extract","id":"review-1"}}
                """), "reviewer").status());
        var longId = "r".repeat(129);
        var invalidId = JSON.readTree("{\"version\":1,\"action\":\"review.get\",\"ref\":{\"kind\":\"collaboration\",\"id\":\"" + longId + "\"}}");
        assertEquals(400, viewer.dispatch(invalidId, "reviewer").status());
    }

    @Test
    void reviewFallsBackWithoutAppAndRejectsCompletedTask() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> true, ref -> null, null,
                (principal, ref) -> true, null);
        var get = JSON.readTree("""
                {"version":1,"action":"review.get","ref":{"kind":"collaboration","id":"review-no-app"}}
                """);
        var loaded = viewer.dispatch(get, "reviewer");
        assertEquals(200, loaded.status());
        assertEquals("string", loaded.body().at("/task/fields/0/field_type").asText());
        assertEquals("original", loaded.body().at("/viewer/fields/0/values/0/text").asText());
        var submit = JSON.readTree("""
                {"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"review-closed"},
                 "result":{"file_task_id":"review-closed","collaboration_result":[{"field_name":"name",
                   "field_type":"string","field_values":["changed"]}]}}
                """);
        assertEquals(409, viewer.dispatch(submit, "reviewer").status());
        assertEquals(0, reviewSubmissions.get());
    }

    @Test
    void httpReviewRouteAcceptsTableSizedBodyAndRejectsOversizedRequests() throws Exception {
        var viewer = new ViewerHandler(client, (principal, ref) -> true, ref -> null, null,
                (principal, ref) -> true, null);
        HttpServer endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/sdk", viewer.asHttpHandler(exchange -> "reviewer"));
        endpoint.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + endpoint.getAddress().getPort() + "/sdk");
            String valid = "{\"version\":1,\"action\":\"review.get\",\"ref\":{\"kind\":\"collaboration\",\"id\":\"review-1\"}}";
            var http = HttpClient.newHttpClient();
            var response = http.send(HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString(valid + " ".repeat(6000))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            var oversized = http.send(HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString(valid + " ".repeat(5 * 1024 * 1024))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(413, oversized.statusCode());
        } finally { endpoint.stop(0); }
    }

    @Test
    void reviewSubmissionValidatesScalarAndTableWireShapes() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> true, ref -> null, null,
                (principal, ref) -> true, null);
        String prefix = "{\"version\":1,\"action\":\"review.submit\",\"ref\":{\"kind\":\"collaboration\",\"id\":\"review-1\"},\"result\":{\"file_task_id\":\"review-1\",\"collaboration_result\":[";
        String suffix = "]}}";
        for (String field : List.of(
                "{\"field_name\":\"invoice_number\",\"field_type\":\"string\",\"field_values\":[12]}",
                "{\"field_name\":\"invoice_number\",\"field_type\":\"string\",\"field_values\":[\"a\"],\"table_values\":[]}",
                "{\"field_name\":\"items\",\"field_type\":\"table\",\"table_values\":[[\"bad\"]]}",
                "{\"field_name\":\"items\",\"field_type\":\"table\",\"table_values\":[[{\"field_values\":[{\"field_value\":\"a\"}]}]]}",
                "{\"field_name\":\"items\",\"field_type\":\"table\",\"table_values\":[[{\"field_name\":\"item_name\",\"field_values\":[\"bad\"]}]]}"
        )) assertEquals(400, viewer.dispatch(JSON.readTree(prefix + field + suffix), "reviewer").status());
        assertEquals(0, reviewSubmissions.get());
        String table = "{\"field_name\":\"items\",\"field_type\":\"table\",\"table_values\":[[{\"field_name\":\"item_name\",\"field_values\":[{\"field_value\":\"Pen\",\"references\":[]}]}]]}";
        assertEquals(200, viewer.dispatch(JSON.readTree(prefix + table + suffix), "reviewer").status());
        assertEquals(1, reviewSubmissions.get());
    }

    @Test
    void reviewPageImagesEnableMatchingCoordinatesWithoutAddingUnmatchedOnes() throws IOException {
        var viewer = new ViewerHandler(client, (principal, ref) -> true,
                ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "invoice.pdf"), null,
                (principal, ref) -> true, (principal, ref, task) -> new ViewerHandler.ReviewAssets(null,
                List.of(new ViewerHandler.ReviewPage(1, 100, 100,
                        new ViewerHandler.Preview("/page/1.png", "image/png", "page.png"))), null));
        var request = JSON.readTree("""
                {"version":1,"action":"review.get","ref":{"kind":"collaboration","id":"review-1"}}
                """);
        var result = viewer.dispatch(request, "owner");
        assertEquals(200, result.status());
        assertEquals("/page/1.png", result.body().at("/viewer/pages/0/preview/url").asText());
        assertEquals(100, result.body().at("/viewer/pages/0/width").asInt());
        assertEquals(10, result.body().at("/viewer/fields/0/values/0/sources/0/points/0/0").asInt());
        var noGeometry = new ViewerHandler(client, (principal, ref) -> true,
                ref -> new ViewerHandler.Preview("/original.pdf", "application/pdf", "invoice.pdf"));
        assertTrue(noGeometry.dispatch(request, "owner").body().at("/viewer/fields/0/values/0/sources/0/points").isMissingNode());
    }

    @Test
    void concurrentReviewSubmissionsAreRejectedWhileFirstIsInFlight() throws Exception {
        var viewer = new ViewerHandler(client, (principal, ref) -> true, ref -> null, null,
                (principal, ref) -> true, null);
        var request = JSON.readTree("""
                {"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"review-1"},
                 "result":{"file_task_id":"review-1","collaboration_result":[{"field_name":"invoice_number",
                   "field_type":"string","field_values":["INV-002"]}]}}
                """);
        reviewReadEntered = new CountDownLatch(1);
        reviewReadRelease = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> viewer.dispatch(request, "reviewer"));
            assertTrue(reviewReadEntered.await(3, TimeUnit.SECONDS));
            assertEquals(409, viewer.dispatch(request, "reviewer").status());
            reviewReadRelease.countDown();
            assertEquals(200, first.get(5, TimeUnit.SECONDS).status());
            assertEquals(1, reviewSubmissions.get());
        } finally {
            reviewReadRelease.countDown();
            executor.shutdownNow();
        }
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            assertEquals("local-smoke", exchange.getRequestHeaders().getFirst("X-API-KEY"));
            String route = exchange.getRequestURI().getPath().substring(PREFIX.length());
            switch (route) {
                case "/app-list" -> {
                    assertEquals("GET", exchange.getRequestMethod());
                    String query = exchange.getRequestURI().getQuery();
                    assertTrue(query.contains("app_name=开票 表单"));
                    assertTrue(query.contains("sort[]=app_name") && query.contains("sort[]=-updated_at"));
                    assertTrue(query.contains("owner_only=true"));
                    write(exchange, 200, "{\"code\":\"success\",\"data\":{\"list\":[]}}");
                }
                case "/app/doc/extract" -> {
                    assertEquals("POST", exchange.getRequestMethod());
                    var request = JSON.readTree(exchange.getRequestBody());
                    assertEquals("preset-1", request.path("app_id").asText());
                    write(exchange, 200, "{\"code\":\"success\",\"data\":{\"accepted\":true}}");
                }
                case "/user/payment" -> write(exchange, 200, "{\"remaining_credits\":10}");
                case "/collaboration/task/review-1" -> {
                    assertEquals("GET", exchange.getRequestMethod());
                    if (reviewReadEntered != null) {
                        reviewReadEntered.countDown();
                        try { assertTrue(reviewReadRelease.await(5, TimeUnit.SECONDS)); }
                        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
                    }
                    write(exchange, 200, """
                            {"code":"success","data":{"id":"review-1","app_id":"review-app","task_state":2,
                              "file_name":"invoice.png","meta_data":{"api_key":"secret-token"},
                              "extraction_result":[{"field_name":"invoice_number","field_values":[{"field_value":"INV-001"}]}],
                              "collaboration_result":[{"field_name":"invoice_number","field_prompt":"private",
                                "field_values":[{"field_value":"INV-001","references":[{"page_no":1,"points":[{"x":10,"y":10},{"x":20,"y":10},{"x":20,"y":20}]}]}]},
                                {"field_name":"items","table_values":[[{"field_name":"item_name","field_values":["Pencil"]}]]}]}}
                            """);
                }
                case "/collaboration/task/review-no-app" -> write(exchange, 200, """
                        {"code":"success","data":{"id":"review-no-app","task_state":2,
                          "collaboration_result":[{"field_name":"name","field_type":"string","field_values":["original"]}]}}
                        """);
                case "/collaboration/task/review-closed" -> write(exchange, 200, """
                        {"code":"success","data":{"id":"review-closed","task_state":4,
                          "output_result":[{"field_name":"name","field_type":"string","field_values":["original"]}]}}
                        """);
                case "/collaboration/result/update" -> {
                    assertEquals("POST", exchange.getRequestMethod());
                    reviewSubmissions.incrementAndGet();
                    var request = JSON.readTree(exchange.getRequestBody());
                    assertEquals("review-1", request.path("file_task_id").asText());
                    if ("items".equals(request.at("/collaboration_result/0/field_name").asText())) {
                        assertEquals("Pen", request.at("/collaboration_result/0/table_values/0/0/field_values/0/field_value").asText());
                    } else {
                        assertEquals("INV-002", request.at("/collaboration_result/0/field_values/0").asText());
                    }
                    write(exchange, 200, "{\"code\":\"success\",\"data\":{\"file_status\":4}}");
                }
                case "/app-manage/config" -> {
                    var configRequest = JSON.readTree(exchange.getRequestBody());
                    if ("review-app".equals(configRequest.path("app_id").asText())) write(exchange, 200, """
                            {"code":"success","data":{"app_id":"review-app","extract_fields":[
                              {"field_key":"invoice_key","field_name":"invoice_number","field_type":"string"},
                              {"field_name":"items","field_type":"table","sub_fields":[{"field_name":"item_name","field_type":"string"}]}]}}
                            """);
                    else write(exchange, 200, "{\"code\":\"not_found\",\"message\":\"Missing application\"}");
                }
                case "/app/doc/recognize/query/task/task-1" -> write(exchange, 200, """
                    {"code":"success","data":{"status":4,"doc_recognize_result":[{"page_num":1,
                    "document_content":"![pic](https://upstream.invalid/private-image?x=1&amp;y=2) ![other](https://upstream.invalid/other-image) ![unrelated](https://untrusted.invalid/unrelated)","document_details":[{"text":"Sample"},
                    {"type":"Picture","text":"https://upstream.invalid/private-image?x=1&y=2"},
                    {"type":"Picture","text":"https://upstream.invalid/other-image"},
                    {"type":"img","text":"扫描件中的图片描述"}]},
                    {"page_num":2,"document_content":"![same image on other page](https://upstream.invalid/private-image?x=1&amp;y=2)","document_details":[]}]}}
                    """);
                case "/app/doc/extract/query/task/task-1" -> write(exchange, 200, """
                    {"code":"success","data":{"status":4,"extraction_result":[{"field_name":"Items",
                    "field_values":[[{"field_name":"Name","field_values":[{"field_value":"ACME","references":[
                    {"page_no":1,"points":[{"x":25,"y":30},{"x":200,"y":30},{"x":200,"y":60}]},
                    {"page_no":2}]}]}]]}]}}
                    """);
                case "/webhook/events" -> {
                    exchange.getResponseHeaders().set("Location", PREFIX + "/user/payment");
                    write(exchange, 302, "{}");
                }
                default -> write(exchange, 404, "{}");
            }
        }
    }

    private void replyToUpload(HttpExchange exchange) throws IOException {
        try (exchange) {
            upload.set(new UploadCapture(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("X-API-KEY"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestBody().readAllBytes()));
            write(exchange, 200, """
                    {"code":"success","data":{"id":"file-1","download_url":"https://example.com/file-1.pdf"}}
                    """);
        }
    }

    private record UploadCapture(String method, String path, String apiKey, String contentType, byte[] body) {}

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("X-Request-ID", "smoke-req");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
