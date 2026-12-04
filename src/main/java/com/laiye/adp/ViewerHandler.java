package com.laiye.adp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** The browser viewer and collaboration protocol for an optional /adp-sdk route. */
public final class ViewerHandler {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> ACTIONS = Set.of("task.status", "viewer.result", "viewer.preview", "review.get", "review.submit");
    private static final int MAX_BODY_BYTES = 5 * 1024 * 1024;

    public record Ref(String kind, String id) {}
    /** Identity of an image block within a parse result. */
    public record ImageBlock(String id, int page, int index, String sourceUrl) {}
    /** Maps an authorized task's image block to a host-controlled same-origin URL. */
    @FunctionalInterface public interface ImageUrl {
        String resolve(String principal, Ref ref, ImageBlock block);
    }
    /** Same-origin Markdown or spreadsheet preview supplied and authorized by the host. */
    public record NativePreview(String kind, String url, String name) {
        public NativePreview {
            if (!Set.of("spreadsheet", "markdown").contains(kind) || !isSameOriginPath(url) || name == null)
                throw new IllegalArgumentException("Native preview requires a kind, name and same-origin path");
        }
        Map<String, String> descriptor() { return Map.of("kind", kind, "url", url, "name", name); }
    }
    /** Resolve a native preview only after the task has passed host authorization. */
    @FunctionalInterface public interface ReviewSource {
        ReviewAssets resolve(String principal, Ref ref, JsonNode task);
    }
    /** One authorized page image corresponding to the same extraction coordinates. */
    public record ReviewPage(int page, int width, int height, Preview preview) {
        public ReviewPage {
            if (page < 1 || width < 1 || height < 1 || preview == null || !preview.mime().startsWith("image/"))
                throw new IllegalArgumentException("A review page needs positive dimensions and a same-origin image preview");
        }
    }
    /** The host can supply original, per-page and native document resources independently. */
    public record ReviewAssets(Preview preview, java.util.List<ReviewPage> pages, NativePreview documentPreview) {
        public ReviewAssets { pages = pages == null ? java.util.List.of() : java.util.List.copyOf(pages); }
    }
    public record Preview(String url, String mime, String name, Integer width, Integer height) {
        public Preview(String url, String mime, String name) {
            this(url, mime, name, null, null);
        }

        public Preview {
            if (url == null || !url.startsWith("/") || url.startsWith("//") || url.contains("\\")
                    || url.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Preview URL must be a same-origin path");
            }
            if (mime == null || !Set.of("application/pdf", "image/jpeg", "image/png").contains(mime)) {
                throw new IllegalArgumentException("Preview must be a PDF, JPEG or PNG");
            }
            if ((width == null) != (height == null) || (width != null && (width < 1 || height < 1))) {
                throw new IllegalArgumentException("Preview dimensions must both be positive");
            }
            Objects.requireNonNull(name, "name");
        }

        Map<String, String> descriptor() {
            return Map.of("url", url, "mime", mime, "name", name);
        }
    }
    public record Reply(int status, JsonNode body) {}

    private final AdpClient client;
    private final BiPredicate<String, Ref> canView;
    private final Function<Ref, Preview> preview;
    private final ImageUrl imageUrl;
    private final BiPredicate<String, Ref> canSubmit;
    private final ReviewSource reviewSource;
    private final Set<String> submitting = ConcurrentHashMap.newKeySet();

    /**
     * The host checks the authenticated user against its document permissions.
     * The preview callback supplies a same-origin resource protected by those permissions.
     */
    public ViewerHandler(AdpClient client, BiPredicate<String, Ref> canView, Function<Ref, Preview> preview) {
        this(client, canView, preview, null);
    }

    /** The optional image callback runs only after authorization succeeds. */
    public ViewerHandler(AdpClient client, BiPredicate<String, Ref> canView, Function<Ref, Preview> preview,
                         ImageUrl imageUrl) {
        this(client, canView, preview, imageUrl, (principal, ref) -> false, null);
    }

    /** The host separately authorizes submissions; source URLs must be access controlled. */
    public ViewerHandler(AdpClient client, BiPredicate<String, Ref> canView, Function<Ref, Preview> preview,
                         ImageUrl imageUrl, BiPredicate<String, Ref> canSubmit, ReviewSource reviewSource) {
        this.client = Objects.requireNonNull(client);
        this.canView = Objects.requireNonNull(canView);
        this.preview = Objects.requireNonNull(preview);
        this.imageUrl = imageUrl;
        this.canSubmit = Objects.requireNonNull(canSubmit);
        this.reviewSource = reviewSource;
    }

    public Reply dispatch(JsonNode request, String principal) {
        if (principal == null || principal.isBlank()) {
            return error(401, "unauthenticated", "Sign in to view this document");
        }
        if (request == null || !request.isObject() || !request.path("version").isIntegralNumber()
                || !request.path("version").canConvertToInt() || request.path("version").intValue() != 1) {
            return error(400, "bad_request", "Viewer request version 1 is required");
        }
        String action = request.path("action").asText();
        JsonNode refNode = request.path("ref");
        Ref ref = new Ref(refNode.path("kind").asText(), refNode.path("id").asText());
        boolean review = "review.get".equals(action) || "review.submit".equals(action);
        if (!ACTIONS.contains(action) || !(review ? "collaboration".equals(ref.kind()) : Set.of("parse", "extract").contains(ref.kind()))
                || !refNode.path("id").isTextual() || !ref.id().matches(review ? "[A-Za-z0-9_-]{1,128}" : "[A-Za-z0-9_-]{1,256}")) {
            return error(400, "bad_request", "Choose a viewer action and task reference");
        }
        if (!canView.test(principal, ref)) {
            return error(404, "not_found", "Document not found");
        }
        if ("review.submit".equals(action) && !canSubmit.test(principal, ref)) {
            return error(403, "forbidden", "Review submission is not authorized");
        }
        boolean submittingReview = "review.submit".equals(action);
        if (submittingReview && !submitting.add(ref.id()))
            return error(409, "review_in_progress", "A submission for this task is already in progress");

        try {
            if (review) {
                JsonNode task = client.collaboration().getTask(ref.id()).path("data");
                if (!task.isObject() || !ref.id().equals(task.path("id").asText()))
                    return error(502, "upstream_response", "ADP did not return the requested review task");
                if ("review.submit".equals(action) && task.path("task_state").asInt() != 2)
                    return error(409, "task_state", "Review task is no longer pending");
                JsonNode config = JSON.createObjectNode();
                String appId = task.path("app_id").asText();
                if (!appId.isBlank()) {
                    JsonNode response = client.applications().getConfig(Map.of("app_id", appId));
                    if (!response.path("data").isObject()) return error(502, "upstream_response", "Application configuration unavailable");
                    config = response.path("data");
                }
                if ("review.submit".equals(action)) {
                    JsonNode result = request.path("result");
                    JsonNode normalized = CollaborationResult.from(task, config, null, null, java.util.List.of()).path("task");
                    if (!validSubmission(ref, result, normalized)) return error(400, "bad_review", "Review fields or task do not match");
                    ObjectNode clean = JSON.createObjectNode();
                    clean.set("file_task_id", result.path("file_task_id"));
                    clean.set("collaboration_result", result.path("collaboration_result"));
                    return ok(client.collaboration().submitResult(clean));
                }
                ReviewAssets assets = reviewSource == null ? null : reviewSource.resolve(principal, ref, task.deepCopy());
                Preview original = assets != null && assets.preview() != null ? assets.preview() : preview.apply(ref);
                return ok(CollaborationResult.from(task, config, original,
                        assets == null ? null : assets.documentPreview(), assets == null ? java.util.List.of() : assets.pages()));
            }
            if ("viewer.preview".equals(action)) {
                Preview asset = preview.apply(ref);
                return asset == null ? error(404, "preview_unavailable", "Preview unavailable") : ok(asset.descriptor());
            }

            JsonNode envelope = "parse".equals(ref.kind()) ? client.documents().queryParse(ref.id())
                    : client.documents().queryExtract(ref.id());
            JsonNode data = envelope.path("data");
            if (!data.isObject()) {
                return error(502, "upstream_response", "ADP did not return task data");
            }
            String state = state(data.path("status"));
            if ("task.status".equals(action)) {
                return ok(Map.of("state", state, "ref", ref));
            }
            if (!"done".equals(state)) {
                return error(409, "task_" + state, "Document result is unavailable");
            }
            return ok(ViewerResult.from(ref.kind(), data, preview.apply(ref),
                    imageUrl == null ? null : block -> imageUrl.resolve(principal, ref, block)));
        } catch (AdpException exception) {
            if (exception.statusCode() == 404) {
                return error(404, "not_found", "Document not found");
            }
            return error(502, "upstream_error", "Unable to read this task from ADP");
        } catch (UncheckedIOException exception) {
            return error(502, "upstream_error", "Unable to connect to ADP");
        } catch (IllegalArgumentException exception) {
            return error(400, "bad_request", "Invalid review data or preview");
        } finally {
            if (submittingReview) submitting.remove(ref.id());
        }
    }

    private static boolean isSameOriginPath(String path) {
        return path != null && path.startsWith("/") && !path.startsWith("//") && !path.contains("\\")
                && path.chars().noneMatch(Character::isISOControl);
    }

    private static boolean validSubmission(Ref ref, JsonNode result, JsonNode task) {
        if (!result.isObject() || !ref.id().equals(result.path("file_task_id").asText()) ||
                !result.path("collaboration_result").isArray() || result.path("collaboration_result").isEmpty()) return false;
        Set<String> names = new HashSet<>();
        for (JsonNode field : task.path("collaboration_result")) {
            String name = field.path("field_name").asText();
            if (name.isBlank() || !names.add(name)) return false;
        }
        if (names.isEmpty()) return false;
        Set<String> submitted = new HashSet<>();
        for (JsonNode field : result.path("collaboration_result")) {
            String name = field.path("field_name").asText();
            if (!field.isObject() || !names.contains(name) || !submitted.add(name) ||
                    !Set.of("string", "date", "table").contains(field.path("field_type").asText())) return false;
            JsonNode previous = null;
            for (JsonNode item : task.path("collaboration_result")) if (name.equals(item.path("field_name").asText())) { previous = item; break; }
            if (previous == null) return false;
            if (!field.path("field_type").asText().equals(previous.path("field_type").asText())) return false;
            if ("table".equals(field.path("field_type").asText())) {
                if (field.has("field_values") || !field.path("table_values").isArray()) return false;
                for (JsonNode row : field.path("table_values")) {
                    if (!row.isArray()) return false;
                    for (JsonNode cell : row) {
                        if (!cell.isObject() || !cell.path("field_name").isTextual() || cell.path("field_name").asText().isBlank()
                                || !cell.path("field_values").isArray()) return false;
                        for (JsonNode value : cell.path("field_values"))
                            if (!value.isObject() || !value.path("field_value").isTextual()
                                    || (value.has("references") && !value.path("references").isArray())) return false;
                    }
                }
                JsonNode oldRows = previous.has("table_values") ? previous.path("table_values") : previous.path("field_values");
                if (oldRows.isArray() && !oldRows.isEmpty() && field.path("table_values").isEmpty()) return false;
            } else {
                if (field.has("table_values") || !field.path("field_values").isArray()) return false;
                for (JsonNode value : field.path("field_values")) if (!value.isTextual()) return false;
                JsonNode oldValues = previous.path("field_values");
                if (oldValues.isArray() && field.path("field_values").size() < oldValues.size()) return false;
            }
        }
        return true;
    }

    public HttpHandler asHttpHandler(Function<HttpExchange, String> resolvePrincipal) {
        Objects.requireNonNull(resolvePrincipal);
        return exchange -> {
            try (exchange) {
                Reply reply;
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.getResponseHeaders().set("Allow", "POST");
                    reply = error(405, "method_not_allowed", "Use POST");
                } else {
                    byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                    if (body.length > MAX_BODY_BYTES) {
                        reply = error(413, "request_too_large", "Viewer request is too large");
                    } else {
                        reply = decodeRequest(body, resolvePrincipal.apply(exchange));
                    }
                }
                byte[] bytes = JSON.writeValueAsBytes(reply.body());
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                exchange.getResponseHeaders().set("Cache-Control", "private, no-store");
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        };
    }

    private Reply decodeRequest(byte[] body, String principal) {
        try {
            return dispatch(JSON.readTree(body), principal);
        } catch (IOException exception) {
            return error(400, "bad_request", "Request must contain JSON");
        }
    }

    private static String state(JsonNode status) {
        return switch (status.asText()) {
            case "4", "success" -> "done";
            case "0", "1", "2", "pending", "running" -> "pending";
            default -> "error";
        };
    }

    private static Reply ok(Object value) {
        return new Reply(200, JSON.valueToTree(value));
    }

    private static Reply error(int status, String code, String message) {
        return new Reply(status, JSON.valueToTree(Map.of("error", Map.of("code", code, "message", message))));
    }
}
