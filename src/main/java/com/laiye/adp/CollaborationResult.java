package com.laiye.adp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/** Converts an authorized collaboration task to the shared review-view contract. */
final class CollaborationResult {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> TASK_KEYS = List.of("id", "task_number", "app_id", "app_name", "rule_id",
            "rule_name", "file_id", "file_name", "data_name", "task_state", "task_state_name", "created_at",
            "updated_at", "completed_time");
    private static final List<String> FIELD_KEYS = List.of("field_verify_state", "field_confidence", "calibrated_confidence", "matched_reason");
    private static final List<String> VALUE_KEYS = List.of("field_value", "field_value_translation", "field_confidence", "calibrated_confidence");
    private static final List<String> LOCATION_KEYS = List.of("type", "sheet_index", "sheet_name", "cell_range", "image_id", "anchor_range", "image_bbox", "image_size", "sheetIndex", "sheetName", "cellRange", "imageId", "anchorRange", "imageBbox", "imageSize");
    private static final List<String> REFERENCE_KEYS = new ArrayList<>(LOCATION_KEYS);
    static { REFERENCE_KEYS.addAll(List.of("page_no", "page_num", "points", "search_text")); }
    private CollaborationResult() {}

    static ObjectNode from(JsonNode task, JsonNode config, ViewerHandler.Preview preview,
                           ViewerHandler.NativePreview nativeSource, List<ViewerHandler.ReviewPage> pagePreviews) {
        if (!task.isObject() || !task.path("id").isTextual() || task.path("id").asText().isBlank()
                || !task.path("task_state").isIntegralNumber() || task.path("task_state").asInt() < 1
                || task.path("task_state").asInt() > 6) throw new IllegalArgumentException("Invalid review task");
        if (config.hasNonNull("app_id") && !config.path("app_id").asText().equals(task.path("app_id").asText()))
            throw new IllegalArgumentException("Review configuration belongs to a different application");
        List<JsonNode> configs = objects(config.path("extract_fields"));
        List<JsonNode> related = new ArrayList<>();
        for (String group : List.of("extraction_result", "collaboration_result", "output_result"))
            related.addAll(objects(task.path(group)));
        ObjectNode out = select(task, TASK_KEYS);
        for (String group : List.of("extraction_result", "collaboration_result", "output_result")) {
            ArrayNode target = out.putArray(group);
            for (JsonNode field : objects(task.path(group))) target.add(field(field, configs, related));
        }
        for (String neighbor : List.of("prev_task", "next_task")) {
            JsonNode item = task.path(neighbor);
            if (item.isObject() && !item.path("id").asText().isEmpty()) out.putObject(neighbor).set("id", item.path("id").deepCopy());
        }
        ArrayNode validations = out.putArray("task_overall_validation");
        for (JsonNode item : objects(task.path("task_overall_validation"))) validations.add(field(item, List.of(), List.of()));
        JsonNode ranges = task.path("document_classification_detail").path("detected_ranges");
        if (task.path("document_classification_detail").isObject()) {
            ArrayNode selected = out.putObject("document_classification_detail").putArray("detected_ranges");
            for (JsonNode item : objects(ranges)) selected.add(select(item, List.of("document_type", "confidence_score", "pages")));
        }
        int state = task.path("task_state").asInt();
        JsonNode fields = state == 2 ? out.path("collaboration_result") :
                ((state == 3 || state == 4) && task.path("output_result").isArray() ? out.path("output_result") :
                        (out.path("collaboration_result").isEmpty() ? out.path("extraction_result") : out.path("collaboration_result")));
        out.set("fields", fields.deepCopy());
        if (nativeSource != null) out.set("document_preview", JSON.valueToTree(nativeSource.descriptor()));
        ObjectNode raw = JSON.createObjectNode().set("extraction_result", fields.deepCopy());
        // Points are exposed only when they match a host-provided page image and its size.
        Set<Integer> geometryPages = new HashSet<>();
        if (preview != null && preview.mime().startsWith("image/") && preview.width() != null) geometryPages.add(1);
        Set<Integer> seenPages = new HashSet<>();
        for (ViewerHandler.ReviewPage item : pagePreviews) {
            if (!seenPages.add(item.page()))
                throw new IllegalArgumentException("Duplicate review page previews");
            geometryPages.add(item.page());
        }
        restrictReferences(raw, preview == null && pagePreviews.isEmpty(), geometryPages);
        ObjectNode viewer = ViewerResult.from("extract", raw, preview, null);
        if (!pagePreviews.isEmpty()) {
            var pages = new HashMap<Integer, ObjectNode>();
            for (JsonNode page : viewer.path("pages")) pages.put(page.path("page").asInt(), (ObjectNode) page);
            for (ViewerHandler.ReviewPage item : pagePreviews) {
                ObjectNode page = pages.computeIfAbsent(item.page(), number -> {
                    ObjectNode next = JSON.createObjectNode().put("page", number).put("markdown", "");
                    next.putArray("blocks");
                    return next;
                });
                page.put("width", item.width()).put("height", item.height());
                page.set("preview", JSON.valueToTree(item.preview().descriptor()));
            }
            ArrayNode ordered = JSON.createArrayNode();
            pages.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).forEach(entry -> ordered.add(entry.getValue()));
            viewer.set("pages", ordered);
        }
        ObjectNode result = JSON.createObjectNode();
        result.set("task", out);
        result.set("viewer", viewer);
        return result;
    }

    private static List<JsonNode> objects(JsonNode values) {
        List<JsonNode> out = new ArrayList<>();
        if (values.isArray()) for (JsonNode value : values) if (value.isObject()) out.add(value);
        return out;
    }
    private static ObjectNode select(JsonNode source, List<String> keys) {
        ObjectNode out = JSON.createObjectNode();
        for (String key : keys) if (source.has(key)) out.set(key, source.path(key).deepCopy());
        return out;
    }
    private static JsonNode match(JsonNode field, List<JsonNode> candidates) {
        for (String key : List.of("field_key", "field_name")) {
            String value = field.path(key).asText();
            if (!value.isEmpty()) for (JsonNode candidate : candidates) if (value.equals(candidate.path(key).asText())) return candidate;
        }
        return JSON.createObjectNode();
    }
    private static ObjectNode identity(JsonNode field, JsonNode config, JsonNode related) {
        ObjectNode out = JSON.createObjectNode();
        for (String key : List.of("field_key", "field_name")) for (JsonNode item : List.of(field, config, related)) {
            String value = item.path(key).asText();
            if (!value.isEmpty()) { out.put(key, value); break; }
        }
        for (JsonNode item : List.of(field, config, related)) {
            JsonNode raw = item.path("field_type");
            String type = raw.isIntegralNumber() ? switch (raw.asInt()) { case 1 -> "string"; case 2 -> "date"; case 3 -> "table"; case 4 -> "number"; default -> ""; } : raw.asText();
            if (Set.of("string", "date", "table", "number").contains(type)) { out.put("field_type", type); break; }
        }
        return out;
    }
    private static ObjectNode field(JsonNode field, List<JsonNode> configs, List<JsonNode> relatedFields) {
        JsonNode config = match(field, configs);
        List<JsonNode> keyed = relatedFields.stream().filter(item -> !item.path("field_key").asText().isEmpty()).toList();
        ObjectNode out = identity(field, config, match(field, keyed));
        out.setAll(select(field, FIELD_KEYS));
        if (field.path("field_verify_detail").isObject()) out.set("field_verify_detail", select(field.path("field_verify_detail"), List.of("verification_passed", "rule_matched", "matched_reason")));
        if (field.has("references")) out.set("references", refs(field.path("references")));
        nativeSources(field, out);
        JsonNode values = field.has("field_values") ? field.path("field_values") : field.path("field_value");
        JsonNode tables = field.path("table_values");
        boolean legacy = false;
        if (values.isArray()) for (JsonNode item : values) legacy |= item.isArray();
        if (out.path("field_type").asText().equals("table") || legacy || (tables.isArray() && !tables.isEmpty())) {
            out.put("field_type", "table");
            List<JsonNode> columns = objects(config.path("sub_fields"));
            out.set("table_values", rows(tables.isArray() ? tables : legacy ? values : JSON.createArrayNode(), columns));
            ArrayNode actualColumns = out.putArray("columns");
            for (JsonNode column : columns) actualColumns.add(identity(column, JSON.createObjectNode(), JSON.createObjectNode()));
            if (field.path("table_verify_values").isArray()) out.set("table_verify_values", rows(field.path("table_verify_values"), columns));
        } else {
            out.set("field_values", values(values));
            if (field.has("field_verify_values")) out.set("field_verify_values", values(field.path("field_verify_values")));
        }
        return out;
    }
    private static ArrayNode rows(JsonNode rows, List<JsonNode> columns) {
        ArrayNode out = JSON.createArrayNode();
        if (rows.isArray()) for (JsonNode row : rows) if (row.isArray()) {
            ArrayNode next = out.addArray();
            for (JsonNode cell : objects(row)) next.add(field(cell, columns, List.of()));
        }
        return out;
    }
    private static ArrayNode values(JsonNode values) {
        ArrayNode out = JSON.createArrayNode();
        if (values.isArray()) { for (JsonNode item : values) appendValue(out, item); }
        else if (!values.isMissingNode()) appendValue(out, values);
        return out;
    }
    private static void appendValue(ArrayNode out, JsonNode item) {
        if (item.isArray()) return;
        ObjectNode value = item.isObject() ? select(item, VALUE_KEYS) : JSON.createObjectNode().set("field_value", item.deepCopy());
        if (item.has("references")) value.set("references", refs(item.path("references")));
        nativeSources(item, value);
        out.add(value);
    }
    private static JsonNode refs(JsonNode value) {
        if (value.isArray()) {
            ArrayNode out = JSON.createArrayNode();
            for (JsonNode item : value) if (item.isObject() || item.isArray()) out.add(refs(item));
            return out;
        }
        if (value.isObject()) { ObjectNode out = select(value, REFERENCE_KEYS); nativeSources(value, out); return out; }
        return JSON.createArrayNode();
    }
    private static void nativeSources(JsonNode source, ObjectNode target) {
        for (String key : List.of("source_location", "sourceLocation")) if (source.path(key).isObject()) target.set(key, select(source.path(key), LOCATION_KEYS));
    }
    private static void restrictReferences(JsonNode node, boolean remove, Set<Integer> geometryPages) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            if (remove) object.remove("references");
            else if (object.has("points") && !geometryPages.contains(object.path("page_no").asInt(object.path("page_num").asInt()))) object.remove("points");
            object.elements().forEachRemaining(child -> restrictReferences(child, remove, geometryPages));
        } else if (node.isArray()) node.elements().forEachRemaining(child -> restrictReferences(child, remove, geometryPages));
    }
}
