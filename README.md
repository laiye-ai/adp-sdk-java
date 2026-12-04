# ADP Java SDK

**English** · [简体中文](README_CN.md)

Use the Laiye ADP Java SDK to upload documents, parse their contents, and extract fields from a Java service. Its 36 API operations also cover classification, conversion, mainland China invoice verification, app management, human review, webhooks, and account information. Responses are returned as Jackson `JsonNode` objects.

[Installation](#requirements-and-installation) · [First API call](#make-your-first-call) · [Method reference](#public-methods) · [Viewer integration](#use-the-sdk-with-adp-viewer-js)

## Requirements and installation

Use JDK 17 or later and Maven. Version 2.0.0 is distributed through a private GitHub Release. Sign in with a GitHub account that has read access to `laiye-ai/adp-sdk-java`.

Download the [SDK JAR](https://github.com/laiye-ai/adp-sdk-java/releases/download/v2.0.0/adp-sdk-2.0.0.jar) and its [POM](https://github.com/laiye-ai/adp-sdk-java/releases/download/v2.0.0/adp-sdk-2.0.0.pom) into the same directory. Run the following command there. The POM lets Maven resolve the SDK’s Jackson dependency.

```sh
mvn install:install-file "-Dfile=adp-sdk-2.0.0.jar" "-DpomFile=adp-sdk-2.0.0.pom"
```

Configure your Maven application to compile for Java 17 or later (for example, set `<maven.compiler.release>17</maven.compiler.release>` under `<properties>`). Add the following entry under `<dependencies>` in its `pom.xml`.

```xml
<dependency>
  <groupId>com.laiye.adp</groupId>
  <artifactId>adp-sdk</artifactId>
  <version>2.0.0</version>
</dependency>
```

Run the installation on each machine or CI runner that builds the application. To install from a source checkout, run `mvn -B install` at the SDK repository root. The [v2.0.0 release](https://github.com/laiye-ai/adp-sdk-java/releases/tag/v2.0.0) also includes sources and Javadoc for your IDE.

## Configure the API key and region

Keep the API key on your backend. Get a key for your region from [ADP China](https://adp.laiye.com?from=getkey) or [ADP Global](https://adp-global.laiye.com?from=getkey).

Set `ADP_REGION` to `cn` for a China key or `global` for a Global key. Set both variables in the shell that will run your application.

**PowerShell**

```powershell
$env:ADP_API_KEY = "your API key"
$env:ADP_REGION = "cn"
```

**Bash or Zsh**

```sh
export ADP_API_KEY="your API key"
export ADP_REGION="cn"
```

<details>
<summary>Optional client settings</summary>

```java
import com.laiye.adp.AdpClient;
import java.time.Duration;

// To configure explicitly, pass null for baseUrl to use the selected region’s ADP endpoint.
var configured = new AdpClient(
    System.getenv("ADP_API_KEY"), "cn", "laiye", null, Duration.ofSeconds(180)
);
```

| Setting | Behavior |
| --- | --- |
| API Key | The constructor argument takes precedence over `ADP_API_KEY`. Construction fails if neither supplies a key. |
| Region | The constructor argument takes precedence over `ADP_REGION`. Defaults to `cn`. Accepted values are `cn` and `global`. |
| Tenant | The constructor argument takes precedence over `ADP_TENANT`. Defaults to `laiye`. |
| Service URL | The full constructor accepts a `baseUrl` override. Use an HTTPS origin. Loopback HTTP is supported for local development. |
| Timeout | The full constructor sets the timeout for each HTTP request. The default is 180 seconds. An asynchronous business task can continue beyond that timeout. |

</details>

## Make your first call

Create `src/main/java/ListApps.java` in your Maven application. This read-only example lists up to one app visible to your API key.

```java
import com.laiye.adp.AdpClient;
import java.util.Map;

public class ListApps {
    public static void main(String[] args) {
        var adp = new AdpClient();
        var response = adp.applications().list(Map.of("limit", 1));
        System.out.println(response.at("/data/list").toPrettyString());
    }
}
```

Run it from the application directory. The output is a JSON array. An empty array means this key has no visible apps.

```sh
mvn compile exec:java "-Dexec.mainClass=ListApps"
```

Use the field names from the OpenAPI specification. An `Object request` can be a `Map`, a serializable application object, or a `JsonNode`. GET methods take a query parameter map. POST methods take a JSON body. Supply all required business fields in your application.

### Parse a document

```java
var parsed = adp.documents().parse(Map.of(
    "app_id", "ootb_k7m2x9p4v1n8w3q6r5t0y2b4",
    "file_url", "https://files.example.com/report.pdf",
    "model_params", Map.of("recognize_config", Map.of(
        "recognize_mode", "standard", "enable_highlight", 1
    ))
));
System.out.println(parsed.path("data").path("doc_recognize_result").toPrettyString());
```

### Extract with a high-speed preset app

This example uses the high-speed overseas invoice app. Check the public app catalog for your account’s region to confirm preset availability.

```java
var extracted = adp.documents().extract(Map.of(
    "app_id", "ootb_r3s6t9u2v5w8x1y4z7a0b3c6d9e2",
    "file_url", "https://files.example.com/invoice.pdf",
    "enable_highlight", true
));
System.out.println(extracted.path("data").path("extraction_result").toPrettyString());
```

### Extract a one-off list of fields

`extractDirect` calls `/app/doc/extract/direct-fast` in a single request. Supply the file and fields defined by that endpoint. You can use it without creating an app or making a separate parse call.

```java
import java.util.List;

var direct = adp.documents().extractDirect(Map.of(
    "file", Map.of("url", "https://files.example.com/invoice.pdf"),
    "fields", List.of(
        Map.of("name", "Invoice number"),
        Map.of("name", "Total including tax", "prompt", "Extract the total including tax and retain the original currency")
    )
));
System.out.println(direct.toPrettyString());
```

For a local file, read and encode it on the backend before submitting it to ADP.

```java
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

String base64 = Base64.getEncoder().encodeToString(Files.readAllBytes(Path.of("invoice.pdf")));
var local = adp.documents().extractDirect(Map.of(
    "file", Map.of("base64", base64),
    "fields", List.of(Map.of("name", "Invoice number"))
));
```

Each document processing call handles one file. Your application controls file reads, batch scheduling, concurrency limits, and result storage. File uploads and field recommendations are separate, explicit operations.

### Submit an asynchronous task and check its status

```java
var submitted = adp.documents().submitExtract(Map.of(
    "app_id", "YOUR_HIGH_SPEED_APP_ID",
    "file_url", "https://files.example.com/invoice.pdf",
    "enable_highlight", true
));
String taskId = submitted.path("data").path("task_id").asText();
if (taskId.isBlank()) {
    throw new IllegalStateException("The submission response did not contain a task_id");
}

// Save taskId and use the same ID in later requests or background jobs.
var queried = adp.documents().queryExtract(taskId);
System.out.println(queried.toPrettyString());
```

For parsing, use `submitParse` and `queryParse`. Conversion, classification, and routed extraction also have submit and query methods. Your application polls the original ID. After an HTTP success, check `data.status` for the task outcome. A value of `4` indicates success. For in-progress values such as `0/1/2`, keep the ID and query again.

For nonblocking HTTP in your Java application, `executeAsync` returns a `CompletableFuture<JsonNode>`. For a server-side ADP task, use the submit and query operations.

```java
import com.laiye.adp.AdpOperation;

var future = adp.executeAsync(
    AdpOperation.DOCUMENTS_SUBMIT_EXTRACT,
    Map.of("app_id", "YOUR_HIGH_SPEED_APP_ID", "file_url", "https://files.example.com/invoice.pdf"),
    null, null
);
```

### Manage apps

```java
var apps = adp.applications().list(Map.of("limit", 20));
var config = adp.applications().getConfig(Map.of("app_id", "YOUR_APP_ID"));
var updated = adp.applications().update(Map.of("app_id", "YOUR_APP_ID", "app_name", "Updated invoice extraction"));
```

Create, update, publish, and delete operations act on the apps in your account. For request bodies, including field updates and publishing versions, see the [ADP OpenAPI](https://adp-doc.laiye.com/products/adp-api).

### Upload a file independently

```java
import java.nio.file.Path;

var uploaded = adp.files().upload(Path.of("report.pdf"));
String fileId = uploaded.at("/data/id").asText();
String downloadUrl = uploaded.at("/data/download_url").asText();
```

`upload(file, applicationId, sharingScope)` accepts an optional workflow application ID and sharing scope. Pass `null` for omitted arguments. Supported scopes are `user` and `application`. Uploads use the configured region and the fixed path `POST /open/agentic_engine/laiye/files/upload`. [File upload API](https://adp-doc.laiye.com/api-reference/adp-api/workflow-files/upload-doc-flow-file)

For a nonblocking upload, pass `AdpOperation.FILES_UPLOAD` and `new AdpClient.UploadFileRequest(file, applicationId, sharingScope)` to `executeAsync`. The query parameters and task ID can be `null`.

### Retrieve and submit a human review

Use `data.metadata.collaboration_task_id` from the asynchronous extraction response as `reviewId`. When the task state is `2`, submit the confirmed or corrected fields. A successful submission completes the review. Query the task again for `data.output_result`. [Human review API](https://adp-doc.laiye.com/api-reference/collaboration)

```java
import java.util.List;
import java.util.Map;

var task = adp.collaboration().getTask(reviewId);
if (task.at("/data/task_state").asInt() == 2) {
    adp.collaboration().submitResult(Map.of(
        "file_task_id", reviewId,
        "collaboration_result", List.of(Map.of(
            "field_name", "invoice_number", "field_type", "string",
            "field_values", List.of("INV-002")))
    ));
}
```

## Public methods

All business methods return `JsonNode`. In the tables below, `request` is an OpenAPI JSON body, `query` is a map of query parameters, and `taskId` identifies an existing task.

| `documents()` methods | Purpose |
| --- | --- |
| `parse(request)` | Parse synchronously |
| `submitParse(request)` / `queryParse(taskId)` | Submit and query parse tasks |
| `extract(request)` | Extract with a preset or an app in your account |
| `submitExtract(request)` / `queryExtract(taskId)` | Submit and query extraction tasks |
| `extractDirect(request)` | Run high-speed direct extraction with a one-off field list |
| `classify(request)` | Classify synchronously |
| `submitClassification(request)` / `queryClassification(taskId)` | Submit and query classification tasks |
| `routedExtract(request)` | Run routed extraction synchronously |
| `submitRoutedExtract(request)` / `queryRoutedExtract(taskId)` | Submit and query routed extraction tasks |
| `convert(request)` | Convert synchronously |
| `submitConvert(request)` / `queryConvert(taskId)` | Submit and query conversion tasks |
| `verifyInvoice(request)` | Verify mainland China invoices |

| `applications()` methods | Purpose |
| --- | --- |
| `list()` / `list(query)` | List apps |
| `listTemplates()` / `listTemplates(query)` | List extraction templates |
| `create(request)` | Create an app |
| `getConfig(request)` | Retrieve app configuration |
| `update(request)` | Update an app |
| `delete(request)` | Delete an app |
| `publishVersion(request)` | Publish a version |
| `deleteVersion(request)` | Delete a version |
| `generateFields(request)` | Recommend fields from a file |

| Other methods | Purpose |
| --- | --- |
| `webhooks().listEvents()` / `listEvents(query)` | List available event types |
| `webhooks().create(request)` | Create a subscription |
| `webhooks().list()` / `list(query)` | List subscriptions |
| `webhooks().update(request)` / `delete(request)` | Update or delete a subscription |
| `webhooks().queryLogs(request)` | Read delivery logs |
| `account().getPayment()` | Retrieve account credit information |
| `files().upload(file)` / `upload(file, applicationId, sharingScope)` | Upload a local file and retrieve its ID and download URL |
| `collaboration().getTask(taskId)` / `submitResult(request)` | Retrieve a review task and submit confirmed or corrected fields to complete it |
| `execute(operation, request, query, taskId)` | Make a generic synchronous call using an `AdpOperation` enum value for `operation` |
| `executeAsync(operation, request, query, taskId)` | Make a generic nonblocking HTTP call |

## Usage and exception handling

The SDK preserves the OpenAPI `usage` data. Read the values the service returns. Leave missing values unspecified. Filling them with `0` or estimating credits from page counts would change what the service reported.

```java
var usage = extracted.path("data").path("usage");
if (usage.isMissingNode()) {
    usage = extracted.path("usage");
}
if (!usage.isMissingNode() && !usage.isNull()) {
    System.out.println(usage.toPrettyString());
}
```

`num_pages` is the reported number of processed pages. `credits_consumed` and `billing_breakdown` reflect the credits and line items recorded by the service. The bill determines the final charge. If an endpoint omits usage, display it as unavailable.

```java
import com.laiye.adp.AdpException;
import java.io.UncheckedIOException;

try {
    adp.documents().queryExtract(taskId);
} catch (AdpException error) {
    // HTTP or ADP business errors, including a failure code in an HTTP 200 response.
    System.err.println("HTTP=" + error.statusCode() + ", requestId=" + error.requestId());
    // error.response() contains the original JSON when parseable. retryAfter() exposes the Retry-After header when available.
} catch (UncheckedIOException error) {
    // A transport failure, such as a timeout. Check the original task before retrying a billable submission.
    System.err.println(error.getMessage());
}
```

The caller controls retries. Handle refunds and final settlement through the service’s billing process. Use the original task ID, HTTP status, error code, and `Retry-After` value when retrying a query. Original responses can contain document contents. Restrict access to logs accordingly.

## Use the SDK with adp-viewer-js

The browser calls your application’s same-origin `/adp-sdk` endpoint, and the Java SDK calls ADP from the server. Keep the API key and ADP preview access on the backend. You can use the same `AdpClient` for other application endpoints such as `/api/applications` or task submission.

### 1. Associate asynchronous tasks with application documents

The Java `ViewerHandler` resolves existing parsing or extraction task IDs. After submitting a task, store the following associations in your application.

- A `ViewerHandler.Ref("parse", taskId)` or `Ref("extract", taskId)`.
- The authenticated user authorized to view the reference.
- The original document for the task and its protected same-origin preview URL.

Return the reference from your business endpoint and derive the owner from the authenticated session. When you call `submitExtract` with a high-speed app, ADP runs extraction directly without a preceding parse call.

### 2. Mount the viewer and preview endpoints

`ViewerHandler` provides JSON dispatch and an adapter for Java’s standard-library HTTP server. Your application serves the original file through its own GET route. The example mounts handlers on an existing server. Connect `currentUser` to your application’s authentication.

```java
import com.laiye.adp.AdpClient;
import com.laiye.adp.ViewerHandler;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Function;

public final class ViewerBridge {
    public record Document(String owner, byte[] original, String mime, String name,
                           Integer width, Integer height) {}

    public static ViewerHandler mount(HttpServer server, AdpClient adp,
            Map<ViewerHandler.Ref, Document> documents,
            Function<HttpExchange, String> currentUser) {
        var handler = new ViewerHandler(adp,
            (user, ref) -> {
                var doc = documents.get(ref);
                return doc != null && doc.owner().equals(user);
            },
            ref -> {
                var doc = documents.get(ref);
                return doc == null ? null : new ViewerHandler.Preview(
                    "/document-previews/" + ref.kind() + "/" + ref.id(),
                    doc.mime(), doc.name(), doc.width(), doc.height()
                );
            }
        );
        server.createContext("/adp-sdk", handler.asHttpHandler(currentUser));
        server.createContext("/document-previews/", exchange -> {
            String user = currentUser.apply(exchange);
            String[] path = exchange.getRequestURI().getPath().split("/");
            var doc = path.length == 4
                ? documents.get(new ViewerHandler.Ref(path[2], path[3])) : null;
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                send(exchange, 405, "Use GET".getBytes(StandardCharsets.UTF_8), "text/plain");
            } else if (user == null || user.isBlank()) {
                send(exchange, 401, new byte[0], "text/plain");
            } else if (doc == null || !doc.owner().equals(user)) {
                send(exchange, 404, new byte[0], "text/plain");
            } else {
                send(exchange, 200, doc.original(), doc.mime());
            }
        });
        return handler;
    }

    private static void send(HttpExchange exchange, int status, byte[] bytes, String mime) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", mime);
            exchange.getResponseHeaders().set("Cache-Control", "private, no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
        }
    }
}
```

Replace `documents` with your database or file service. For a multithreaded service backed by a map, use a concurrent map and keep large files in persistent storage. For an image, supply the `width` and `height` of the original used to produce the coordinates. Pass `null` for both if the dimensions are unknown.

With an existing web framework, call `handler.dispatch(requestJson, signedInUserId)` and send JSON using `Reply.status()` and `Reply.body()`. This works independently of `HttpServer`.

### 3. Use the component in HTML

Serve the `adp-viewer-js` package files as same-origin static assets and preserve their relative directory layout.

```html
<script type="module" src="/adp-viewer-js/document-viewer.js"></script>
<adp-document-viewer id="viewer" endpoint="/adp-sdk"></adp-document-viewer>
<script type="module">
  await customElements.whenDefined("adp-document-viewer");
  const viewer = document.getElementById("viewer");
  // The application endpoint returns ref after checking the session and document permissions.
  const ref = { kind: "extract", id: "YOUR_EXISTING_TASK_ID" };
  await viewer.load(ref);
</script>
```

The component handles paging, zoom, and result selection. Its separate `adp-viewer-js` package includes a README covering toolbar settings, colors, methods, and events, and a runnable Python and HTML example under `examples/python-html/`. When reusing that frontend, connect it to the Java routes shown above.

### Viewer API and supported behavior

| API | Usage |
| --- | --- |
| `new ViewerHandler(client, canView, preview)` | Provide callbacks for access control and same-origin preview metadata |
| `new ViewerHandler(client, canView, preview, imageUrl)` | Also map an image block from the current task to a same-origin URL |
| `new ViewerHandler(client, canView, preview, imageUrl, canSubmit, reviewSource)` | Enable review tasks, authorize submission separately, and optionally provide same-origin Markdown or spreadsheet previews |
| `dispatch(request, principal)` | Dispatch a version 1 request and return `Reply(status, body)` |
| `asHttpHandler(resolvePrincipal)` | Create a POST JSON handler for an existing `HttpServer` |
| `new ViewerHandler.Ref(kind, id)` | Supported `kind` values are `parse`, `extract`, and `collaboration` |
| `new ViewerHandler.Preview(url, mime, name[, width, height])` | A protected, same-origin original file in PDF, JPEG, or PNG format |
| `new ViewerHandler.NativePreview(kind, url, name)` | A protected, same-origin source resource with `kind` set to `markdown` or `spreadsheet` |
| `new ViewerHandler.ReviewPage(page, width, height, preview)` | A single-page image protected by the host that matches the review coordinates |
| `new ViewerHandler.ReviewAssets(preview, pages, documentPreview)` | An original file, page images, and a native document preview, each supplied as needed |

Send requests in the form `{"version":1,"action":"viewer.result","ref":{"kind":"extract","id":"…"}}`. Supported actions are `task.status`, `viewer.result`, and `viewer.preview`. Use `task.status` to check progress. `viewer.result` reads a completed task and returns HTTP 409 while it is pending. `viewer.preview` describes the original file. Call the component’s `load(ref)` once the task is complete. Your application handles polling.

The same POST endpoint supports the following human review operations.

```json
{"version":1,"action":"review.get","ref":{"kind":"collaboration","id":"TASK_ID"}}
```

The response is `{task, viewer}`. The handler uses the SDK to read the task and its app’s field configuration, then prepares the review fields and source positions. Submit changes using the same task reference.

```json
{"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"TASK_ID"},"result":{"file_task_id":"TASK_ID","collaboration_result":[{"field_name":"invoice_number","field_type":"string","field_values":["INV-002"]}]}}
```

Submission requires an explicit `canSubmit` callback and a successful task authorization check. The original constructors provide read-only access. Before submission, the handler revalidates the task state, field names and types, and permitted reductions in existing values. It rejects concurrent submissions for the same task within one handler instance. Coordinate across processes in the host application. The maximum request body is 5 MiB. Larger requests return HTTP 413. If the outcome is uncertain, use `review.get` to check before retrying. The handler sends no automatic retry.

The `preview` callback can provide a same-origin PDF, PNG, or JPEG for the review task. After authorization, `reviewSource` can return `ReviewAssets`. Its `pages` can include page images and dimensions matching the task coordinates. Its `documentPreview` can provide a `NativePreview` for Markdown or Excel. Supply the component’s spreadsheet manifest for spreadsheet previews. Optional items may be `null` or empty lists. The host serves original files, page images, and spreadsheet images through same-origin GET routes. Check task and resource access on each request and restrict fetches to resources associated with the task.

For example, if the host has the source document and a protected image for page one, it can return the following value.

```java
var handler = new ViewerHandler(adp, canView, preview, imageUrl, canSubmit,
    (principal, ref, task) -> new ViewerHandler.ReviewAssets(null,
        java.util.List.of(new ViewerHandler.ReviewPage(1, 1240, 1754,
            new ViewerHandler.Preview("/document-previews/" + ref.id() + "/page/1.png", "image/png", "page-1.png"))),
        null));
```

Supply the page image dimensions and path for the specific task and recheck authorization when the image is requested. The `preview` callback continues to supply the original PDF. Without matching page images, PDF navigation is limited to pages identified by the result.

Use the fourth argument to map image blocks to protected, same-origin resources served by your application.

```java
var handler = new ViewerHandler(adp, canView, preview,
    (principal, ref, block) -> "/document-images/" + ref.id() + "/" + block.id());
```

The callback runs after task authorization. Treat `block.sourceUrl()` as untrusted input for server-side mapping. The raw Markdown or `imageMap` can contain that reference, so keep API keys and other credentials out of image URLs. Bind each image to its task, validate permitted source addresses, and reject redirects and arbitrary URL proxying. Implement the corresponding GET route and check the current user’s access to both task and image on each request. The viewer shows a placeholder if the mapping is absent or returns a cross-origin path. Full-page Markdown reuses the mapping for the same image block. Other cross-origin image URLs remain unchanged.

The Java handler works with existing asynchronous tasks. Your application owns source file storage and downloads. Synchronous results, including `direct-fast` responses, can be used directly in business code. To display one in the component, adapt it to the [viewer result schema](contracts/viewer-result.schema.json) and call `show(result)`. The handler does not provide synchronous result registration, an `asset()` method, or automatic PDF page conversion.

Image highlights are precise when coordinates, preview, and dimensions match. The built-in Java PDF adapter previews the original file and navigates to known pages. For precise PDF highlights, your application must supply matching `pages[].preview` resources, dimensions (`width` and `height`), or normalized `polygon` coordinates as appropriate. Protect access to each page resource. The page preparation shown in the Python example is specific to the Python handler.

## Local verification

```sh
mvn -B test
```

The default tests use local HTTP fixtures to verify requests, errors, and authorization. To check live connectivity with an authorized account for the intended region, run the read-only test below.

```sh
mvn -B -Dtest=AdpLiveSmokeTest -Dadp.live=true test
```

This test queries the app list. End-to-end parsing and extraction require separate tests with documents.

## Releases and license

Push a version tag such as `v2.0.1` to test the SDK and create a private GitHub Release with the binary JAR, POM, sources, and Javadoc. A manual run of the Release workflow tests and builds the artifacts.

Maven Central publishing is optional. Once the organization has commercial publishing access, store the Portal token username and password in the repository's Actions secrets as `CENTRAL_USERNAME` and `CENTRAL_PASSWORD`. Publish the signing key's public half to a keyserver and store its ASCII-armored private key in `MAVEN_GPG_KEY`. If the key has a passphrase, store it in `MAVEN_GPG_PASSPHRASE`. Set the Actions variable `PUBLISH_TO_MAVEN_CENTRAL` to `true` to enable Central publishing for subsequent version tags.

This SDK is distributed under the [Laiye Commercial License Agreement](LICENSE).
