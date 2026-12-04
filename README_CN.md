# ADP Java SDK

[English](README.md) · **简体中文**

使用来也 ADP Java SDK，可以在 Java 服务中上传文档、解析内容和抽取字段。SDK 提供 36 个 API 操作，也支持分类、转换、国内发票验真、应用管理、人机协同、Webhook 和账号查询。响应以 Jackson 的 `JsonNode` 对象返回。

[安装](#环境与安装) · [第一次调用](#第一次调用) · [方法清单](#公开方法清单) · [接入查看组件](#与-adp-viewer-js-搭配)

## 环境与安装

需要 JDK 17 或以上版本和 Maven。2.0.0 通过私有 GitHub Release 分发，请先登录对 `laiye-ai/adp-sdk-java` 有读取权限的 GitHub 账号。

将 [SDK 主 JAR](https://github.com/laiye-ai/adp-sdk-java/releases/download/v2.0.0/adp-sdk-2.0.0.jar) 和配套的 [POM](https://github.com/laiye-ai/adp-sdk-java/releases/download/v2.0.0/adp-sdk-2.0.0.pom) 下载到同一目录，在该目录运行以下命令。Maven 会根据 POM 解析 SDK 使用的 Jackson 依赖。

```sh
mvn install:install-file "-Dfile=adp-sdk-2.0.0.jar" "-DpomFile=adp-sdk-2.0.0.pom"
```

在业务项目的 `pom.xml` 中将编译目标设为 Java 17 或以上版本，例如在 `<properties>` 中设置 `<maven.compiler.release>17</maven.compiler.release>`。再将以下依赖加入 `<dependencies>`。

```xml
<dependency>
  <groupId>com.laiye.adp</groupId>
  <artifactId>adp-sdk</artifactId>
  <version>2.0.0</version>
</dependency>
```

每台构建业务项目的开发机或 CI 运行器都需要安装一次 SDK。如需从源码安装，在 SDK 仓库根目录运行 `mvn -B install`。[v2.0.0 发布页](https://github.com/laiye-ai/adp-sdk-java/releases/tag/v2.0.0) 还提供可供 IDE 使用的源码和 Javadoc。

## 配置 API Key 与区域

请将 API Key 保存在业务后端。根据账号所在区域获取 Key。[中国区](https://adp.laiye.com?from=getkey) · [全球区](https://adp-global.laiye.com?from=getkey)

中国区 Key 对应 `ADP_REGION=cn`，全球区 Key 对应 `ADP_REGION=global`。请在运行应用的终端里设置这两个变量。

**PowerShell**

```powershell
$env:ADP_API_KEY = "你的 API Key"
$env:ADP_REGION = "cn"
```

**Bash 或 Zsh**

```sh
export ADP_API_KEY="你的 API Key"
export ADP_REGION="cn"
```

<details>
<summary>客户端可选配置</summary>

```java
import com.laiye.adp.AdpClient;
import java.time.Duration;

// 也可以显式配置。null 的 baseUrl 表示使用区域对应的 ADP 地址。
var configured = new AdpClient(
    System.getenv("ADP_API_KEY"), "cn", "laiye", null, Duration.ofSeconds(180)
);
```

| 配置 | 规则 |
| --- | --- |
| API Key | 构造参数优先，其次 `ADP_API_KEY`；未配置时构造失败 |
| 区域 | 构造参数优先，其次 `ADP_REGION`，默认 `cn`；可选 `cn`、`global` |
| 租户 | 构造参数优先，其次 `ADP_TENANT`，默认 `laiye` |
| 服务地址 | 完整构造函数的 `baseUrl` 可覆盖区域地址；使用 HTTPS 根地址，本机调试允许 loopback HTTP |
| 超时 | 完整构造函数设置单次 HTTP 请求超时，默认 180 秒；不是异步业务任务的完成时限 |

</details>

## 第一次调用

在业务项目中新建 `src/main/java/ListApps.java`。这个只读示例列出当前 API Key 可见的应用，最多返回一条。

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

在业务项目根目录运行。输出为 JSON 数组，空数组表示当前 Key 没有可见应用。

```sh
mvn compile exec:java "-Dexec.mainClass=ListApps"
```

方法接收与 OpenAPI 一致的字段名，`Object request` 可以使用 `Map`、可序列化的业务对象或 `JsonNode`。GET 方法使用查询参数 Map；POST 方法使用 JSON 请求体。SDK 不替业务应用补必填业务字段。

### 解析文档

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

### 使用高速预制应用抽取

下面使用海外发票高速应用。预制应用是否可用，以所连接区域的公开文档为准。

```java
var extracted = adp.documents().extract(Map.of(
    "app_id", "ootb_r3s6t9u2v5w8x1y4z7a0b3c6d9e2",
    "file_url", "https://files.example.com/invoice.pdf",
    "enable_highlight", true
));
System.out.println(extracted.path("data").path("extraction_result").toPrettyString());
```

### 本次指定字段，直接高速抽取

`extractDirect` 直接调用 `/app/doc/extract/direct-fast`，无需先创建应用，也不执行一次额外的解析调用。文件与字段按该接口的请求契约传入：

```java
import java.util.List;

var direct = adp.documents().extractDirect(Map.of(
    "file", Map.of("url", "https://files.example.com/invoice.pdf"),
    "fields", List.of(
        Map.of("name", "发票号码"),
        Map.of("name", "价税合计", "prompt", "提取含税总金额，保留原始币种")
    )
));
System.out.println(direct.toPrettyString());
```

本地文件由业务后端读取并编码，不把本机路径传给远程 ADP：

```java
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

String base64 = Base64.getEncoder().encodeToString(Files.readAllBytes(Path.of("invoice.pdf")));
var local = adp.documents().extractDirect(Map.of(
    "file", Map.of("base64", base64),
    "fields", List.of(Map.of("name", "发票号码"))
));
```

每次文档处理方法处理一份文件；批量调度、文件读取、并发上限与结果持久化由业务应用控制。SDK 没有隐式上传或自动推荐字段步骤。

### 异步提交与续查

```java
var submitted = adp.documents().submitExtract(Map.of(
    "app_id", "YOUR_HIGH_SPEED_APP_ID",
    "file_url", "https://files.example.com/invoice.pdf",
    "enable_highlight", true
));
String taskId = submitted.path("data").path("task_id").asText();
if (taskId.isBlank()) {
    throw new IllegalStateException("提交响应中没有 task_id");
}

// 保存 taskId；后续请求或后台任务使用同一个 ID 查询。
var queried = adp.documents().queryExtract(taskId);
System.out.println(queried.toPrettyString());
```

解析使用 `submitParse` / `queryParse`；转换、分类和路由抽取也提供各自的提交、查询方法。SDK 不自动轮询，不会因查询未完成重新提交任务。HTTP 请求成功不等于业务任务已完成，还需要检查返回的 `data.status`：`4` 表示成功，`0/1/2` 等处理中状态应保留原 ID 续查。

`executeAsync` 是 Java 非阻塞 HTTP 调用，返回 `CompletableFuture<JsonNode>`，与 ADP 服务端异步任务是两个概念：

```java
import com.laiye.adp.AdpOperation;

var future = adp.executeAsync(
    AdpOperation.DOCUMENTS_SUBMIT_EXTRACT,
    Map.of("app_id", "YOUR_HIGH_SPEED_APP_ID", "file_url", "https://files.example.com/invoice.pdf"),
    null, null
);
```

### 应用管理

```java
var apps = adp.applications().list(Map.of("limit", 20));
var config = adp.applications().getConfig(Map.of("app_id", "YOUR_APP_ID"));
var updated = adp.applications().update(Map.of("app_id", "YOUR_APP_ID", "app_name", "新版发票抽取"));
```

创建应用、更新字段、发布版本等方法的请求结构见 [ADP OpenAPI](https://adp-doc.laiye.com/products/adp-api)。修改和删除方法会实际改变账号中的应用。

### 独立上传文件

```java
import java.nio.file.Path;

var uploaded = adp.files().upload(Path.of("report.pdf"));
String fileId = uploaded.at("/data/id").asText();
String downloadUrl = uploaded.at("/data/download_url").asText();
```

`upload(file, applicationId, sharingScope)` 可传工作流应用 ID 和共享范围，省略的参数用 `null`。`sharingScope` 支持 `user` 和 `application`。上传使用已配置的服务区域，请求路径固定为 `POST /open/agentic_engine/laiye/files/upload`。[文件上传 OpenAPI](https://adp-doc.laiye.com/api-reference/adp-api/workflow-files/upload-doc-flow-file)

需要使用通用非阻塞调用时，将 `AdpOperation.FILES_UPLOAD` 和 `new AdpClient.UploadFileRequest(file, applicationId, sharingScope)` 传给 `executeAsync`，查询参数和任务 ID 可传 `null`。

### 查询和提交人机协同审核

`reviewId` 为异步抽取响应的 `data.metadata.collaboration_task_id`。任务状态为 `2` 时，提交本次确认或修正的字段。提交成功会完成审核，之后可重新查询任务并读取 `data.output_result`。[人机协同 OpenAPI](https://adp-doc.laiye.com/api-reference/collaboration)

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

## 公开方法清单

所有业务方法返回 `JsonNode`。下表中的 `request` 表示 OpenAPI JSON 请求体，`query` 表示查询参数 Map，`taskId` 表示已有任务 ID。

| `documents()` 方法 | 用途 |
| --- | --- |
| `parse(request)` | 同步解析 |
| `submitParse(request)` / `queryParse(taskId)` | 提交、查询解析任务 |
| `extract(request)` | 按预制或账号应用抽取 |
| `submitExtract(request)` / `queryExtract(taskId)` | 提交、查询抽取任务 |
| `extractDirect(request)` | 本次指定字段的高速直接抽取 |
| `classify(request)` | 同步分类 |
| `submitClassification(request)` / `queryClassification(taskId)` | 提交、查询分类任务 |
| `routedExtract(request)` | 同步路由抽取 |
| `submitRoutedExtract(request)` / `queryRoutedExtract(taskId)` | 提交、查询路由抽取任务 |
| `convert(request)` | 同步转换 |
| `submitConvert(request)` / `queryConvert(taskId)` | 提交、查询转换任务 |
| `verifyInvoice(request)` | 国内发票验真 |

| `applications()` 方法 | 用途 |
| --- | --- |
| `list()` / `list(query)` | 应用列表 |
| `listTemplates()` / `listTemplates(query)` | 抽取模板列表 |
| `create(request)` | 创建应用 |
| `getConfig(request)` | 应用配置 |
| `update(request)` | 更新应用 |
| `delete(request)` | 删除应用 |
| `publishVersion(request)` | 发布版本 |
| `deleteVersion(request)` | 删除版本 |
| `generateFields(request)` | 按文件生成建议字段 |

| 其他方法 | 用途 |
| --- | --- |
| `webhooks().listEvents()` / `listEvents(query)` | 可订阅事件 |
| `webhooks().create(request)` | 创建订阅 |
| `webhooks().list()` / `list(query)` | 订阅列表 |
| `webhooks().update(request)` / `delete(request)` | 更新、删除订阅 |
| `webhooks().queryLogs(request)` | 推送日志 |
| `account().getPayment()` | 账号积分信息 |
| `files().upload(file)` / `upload(file, applicationId, sharingScope)` | 上传本地文件并获取文件 ID 和下载地址 |
| `collaboration().getTask(taskId)` / `submitResult(request)` | 查询协同任务，提交确认或修正并完成审核 |
| `execute(operation, request, query, taskId)` | 通用同步调用，`operation` 为 `AdpOperation` 枚举 |
| `executeAsync(operation, request, query, taskId)` | 通用非阻塞 HTTP 调用 |

## 用量与异常处理

业务响应原样保留 OpenAPI 的 `usage`。以服务实际返回为准，不缺省补 `0`，不根据页数估算积分：

```java
var usage = extracted.path("data").path("usage");
if (usage.isMissingNode()) {
    usage = extracted.path("usage");
}
if (!usage.isMissingNode() && !usage.isNull()) {
    System.out.println(usage.toPrettyString());
}
```

`num_pages` 为返回的处理页数，`credits_consumed` 和 `billing_breakdown` 按服务已记录金额及明细返回，最终扣费以账单为准。某条路径未返回用量时，业务应用应表示“暂不可用”。

```java
import com.laiye.adp.AdpException;
import java.io.UncheckedIOException;

try {
    adp.documents().queryExtract(taskId);
} catch (AdpException error) {
    // HTTP 或 ADP 业务错误，包括 HTTP 200 中的失败 code。
    System.err.println("HTTP=" + error.statusCode() + ", requestId=" + error.requestId());
    // error.response() 是可解析时的原始 JSON；retryAfter() 是可用的 Retry-After 响应头。
} catch (UncheckedIOException error) {
    // 网络、超时等传输异常；不要据此直接重提交消耗型任务。
    System.err.println(error.getMessage());
}
```

SDK 不自动重试请求，不自动退款或判断最终结算状态。应用可结合原任务 ID、HTTP 状态、错误码和 `Retry-After` 设计查询重试。完整原始响应可能包含业务文档内容，日志输出应按业务权限管理。

## 与 adp-viewer-js 搭配

浏览器组件调用业务系统的同源 `/adp-sdk`，Java SDK 再调用 ADP。浏览器不持有 ADP API Key，也不直接访问 ADP 预览文件。业务系统仍可另外提供 `/api/applications`、提交任务等接口，内部使用同一个 `AdpClient`。

### 1. 绑定异步任务与业务文档

Java 当前的 `ViewerHandler` 基于已有的解析或抽取任务 ID 查询结果。提交任务后，业务系统保存以下关联：

- `ViewerHandler.Ref("parse", taskId)` 或 `Ref("extract", taskId)`；
- 哪个登录用户可以查看该引用；
- 该任务对应的原始文件及受权限保护的同源预览地址。

引用由业务接口返回给浏览器，不接受浏览器自报的 `owner` 作为授权依据。使用 `submitExtract` 时选择高速抽取应用，仍然是直接高速抽取，不会先调用解析。

### 2. 挂载查看与预览接口

`ViewerHandler` 提供 JSON 分发与标准库 HTTP 适配；原文件的 GET 接口由业务系统提供。下面是可复用的挂载代码，不启动额外服务。`currentUser` 必须接入业务系统已有的登录校验：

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

`documents` 可以由业务自己的数据库或文件服务替代。若使用 Map，在多线程服务中应选择并发 Map；不要长期保留大量原文件字节在进程内。图片的 `width`、`height` 必须是该次坐标对应的同一原始图片尺寸；不知道时都传 `null`。

已有 Web 框架也可直接调用 `handler.dispatch(requestJson, signedInUserId)`，按返回的 `Reply.status()` 和 `Reply.body()` 输出 JSON，不需要使用 `HttpServer`。

### 3. 普通 HTML 接入组件

把 `adp-viewer-js` 包文件作为同源静态资源提供，保留组件文件的相对目录关系：

```html
<script type="module" src="/adp-viewer-js/document-viewer.js"></script>
<adp-document-viewer id="viewer" endpoint="/adp-sdk"></adp-document-viewer>
<script type="module">
  await customElements.whenDefined("adp-document-viewer");
  const viewer = document.getElementById("viewer");
  // ref 由已经完成登录和文档权限校验的业务接口提供。
  const ref = { kind: "extract", id: "YOUR_EXISTING_TASK_ID" };
  await viewer.load(ref);
</script>
```

组件负责翻页、缩放和结果选择。独立的 `adp-viewer-js` 组件包内含 README，介绍工具栏、颜色、公开方法和事件。组件包中的 `examples/python-html/` 提供可运行的 Python 与 HTML 示例。复用其中的前端时，将它接到上文的 Java 路由即可。

### 查看接口的公开契约与边界

| API | 用法 |
| --- | --- |
| `new ViewerHandler(client, canView, preview)` | 提供业务权限回调与同源预览描述回调 |
| `new ViewerHandler(client, canView, preview, imageUrl)` | 额外提供当前任务图片块到同源地址的映射回调 |
| `new ViewerHandler(client, canView, preview, imageUrl, canSubmit, reviewSource)` | 接入协同任务，单独授权提交；可提供 Markdown 或表格同源预览 |
| `dispatch(request, principal)` | 分发版本 1 请求，返回 `Reply(status, body)` |
| `asHttpHandler(resolvePrincipal)` | 为已有 `HttpServer` 提供 POST JSON Handler |
| `new ViewerHandler.Ref(kind, id)` | `kind` 支持 `parse`、`extract`、`collaboration` |
| `new ViewerHandler.Preview(url, mime, name[, width, height])` | 受权限保护的同源原文件，支持 PDF、JPEG、PNG |
| `new ViewerHandler.NativePreview(kind, url, name)` | 受权限保护的同源原文资源；`kind` 为 `markdown` 或 `spreadsheet` |
| `new ViewerHandler.ReviewPage(page, width, height, preview)` | 与审核坐标匹配、由宿主保护的单页图片 |
| `new ViewerHandler.ReviewAssets(preview, pages, documentPreview)` | 原文件、逐页图片和原生文档预览；每项可按需提供 |

请求格式为 `{"version":1,"action":"viewer.result","ref":{"kind":"extract","id":"…"}}`。支持 `task.status`、`viewer.result`、`viewer.preview` 三种 action。`task.status` 查询状态；`viewer.result` 只读取已完成任务，任务未完成时返回 HTTP 409；`viewer.preview` 返回原文件描述。组件 `load(ref)` 不会自动轮询，应在任务完成后调用。

同一个 POST 入口还支持以下人机协同操作：

```json
{"version":1,"action":"review.get","ref":{"kind":"collaboration","id":"TASK_ID"}}
```

响应是 `{task, viewer}`。处理器会通过 SDK 读取协同任务和该任务的应用字段配置，准备审核字段与原文定位数据。提交使用同一任务引用：

```json
{"version":1,"action":"review.submit","ref":{"kind":"collaboration","id":"TASK_ID"},"result":{"file_task_id":"TASK_ID","collaboration_result":[{"field_name":"invoice_number","field_type":"string","field_values":["INV-002"]}]}}
```

只有明确提供 `canSubmit` 并通过任务权限校验时才能提交；原来的构造器保持只读。提交前会重新核验任务状态、字段名称、字段类型和可保存的删减范围。同一处理器实例会拒绝对同一任务的并发提交；多进程部署时还需宿主协调。请求体上限为 5 MiB，超限返回 HTTP 413；提交结果不自动重试，调用方应在不确定时使用 `review.get` 回查。

`preview` 回调可为协同任务提供 PDF、PNG 或 JPEG 的同源预览。`reviewSource` 在任务授权后运行，可返回 `ReviewAssets`：其中 `pages` 可包含与该任务坐标匹配的页图和宽高，`documentPreview` 可为 Markdown 或 Excel 提供 `NativePreview`；表格预览需要提供组件要求的表格清单。也可将这些项目设为 `null` 或空列表。文件、页图和表格内图片的同源 GET 路由由宿主提供，访问时仍需核验任务及资源权限，不能将调用方传入的任意 URL 当作代理目标。

例如，宿主已准备任务原文件并提供了受控的第一页图片时，可返回：

```java
var handler = new ViewerHandler(adp, canView, preview, imageUrl, canSubmit,
    (principal, ref, task) -> new ViewerHandler.ReviewAssets(null,
        java.util.List.of(new ViewerHandler.ReviewPage(1, 1240, 1754,
            new ViewerHandler.Preview("/document-previews/" + ref.id() + "/page/1.png", "image/png", "page-1.png"))),
        null));
```

上例中的页图尺寸和路径须由业务系统根据对应任务提供，访问路径时须重新鉴权。`preview` 回调依然提供原始 PDF；没有匹配页图时，PDF 仅保证可确认的页码导航。

图片块可以由宿主提供第四个参数，映射到其自行提供并鉴权的同源资源。例如：

```java
var handler = new ViewerHandler(adp, canView, preview,
    (principal, ref, block) -> "/document-images/" + ref.id() + "/" + block.id());
```

回调仅在任务授权通过后执行；`block.sourceUrl()` 用于服务端映射，其内容不可信。原始 Markdown 或 `imageMap` 中也可能包含同一引用，因此不要将 API Key 等凭据放入图片地址。宿主必须将图片绑定到当前任务、校验可访问的地址范围，并拒绝重定向和任意 URL 代理。宿主需要实现相应 GET 路由，在访问图片时再次校验当前用户对任务及图片的权限。未提供映射或返回非同源路径时显示图片占位。同一页完整 Markdown 中引用已映射图片块的地址也会使用该映射；其他跨源图片不会自动改写。

当前 Java Handler 没有同步结果注册、原文件存储或 `asset()` 下载方法，也不会自动转换 PDF 分页图。同步结果及 `direct-fast` 响应仍可由业务代码直接使用；若要用组件展示，业务后端需按[查看结果契约](contracts/viewer-result.schema.json)提供展示数据，再调用组件的 `show(result)`。

图片在坐标、预览及尺寸一致时可精确高亮。当前 Java 内置适配器的 PDF 支持原文件预览和可确认的页码导航；不能据此承诺 PDF 精确框选。需要 PDF 精确框选时，业务适配层应提供与坐标一致的 `pages[].preview`、`width`、`height` 或归一化 `polygon`，并保护分页资源的访问权限。Python 示例已有的分页准备能力不自动适用于 Java Handler。

## 本地验证

```sh
mvn -B test
```

普通测试使用本机临时 HTTP 响应验证请求、错误和权限契约，不调用线上消耗型接口。需要使用已授权的对应区域账号做只读连通测试时，可运行：

```sh
mvn -B -Dtest=AdpLiveSmokeTest -Dadp.live=true test
```

只读测试查询应用列表，不代表解析或抽取已完成真实业务验收。

## 版本发布与许可

推送版本标签（例如 `v2.0.1`）后，GitHub Actions 会运行测试并创建私有 GitHub Release，附上主 JAR、POM、源码 JAR 和 Javadoc JAR。手动运行 Release 工作流可验证测试和构建。

如需同步发布到 Maven Central，在组织取得商业发布资格后，将 Portal Token 的用户名和密码分别保存到仓库的 Actions Secrets 中，名称为 `CENTRAL_USERNAME` 和 `CENTRAL_PASSWORD`。将签名公钥发布到密钥服务器，把 ASCII 格式的签名私钥保存在 `MAVEN_GPG_KEY` 中。若私钥有口令，将其保存在 `MAVEN_GPG_PASSPHRASE` 中。将 Actions 变量 `PUBLISH_TO_MAVEN_CENTRAL` 设为 `true`，之后推送的版本标签就会触发 Central 发布。

本 SDK 采用[来也商业许可](LICENSE)。
