package com.laiye.adp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ViewerResult {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern HTML_ENTITY = Pattern.compile("&(?:#(x[0-9a-f]+|[0-9]+)|(amp|quot|apos|lt|gt));", Pattern.CASE_INSENSITIVE);

    private ViewerResult() {}

    static ObjectNode from(String kind, JsonNode data, ViewerHandler.Preview preview,
                           Function<ViewerHandler.ImageBlock, String> imageUrl) {
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1).put("kind", kind);
        if (preview != null) {
            result.set("preview", JSON.valueToTree(preview.descriptor()));
        }
        ArrayNode pages = result.putArray("pages");
        ArrayNode fields = result.putArray("fields");
        if ("parse".equals(kind)) {
            for (JsonNode rawPage : data.path("doc_recognize_result")) {
                int pageNo = rawPage.path("page_num").asInt();
                if (pageNo > 0) {
                    addPage(pages, rawPage, pageNo, imageUrl);
                }
            }
        } else {
            for (JsonNode rawField : data.path("extraction_result")) {
                addField(fields, rawField, "field-" + fields.size());
            }
        }
        if (preview != null && preview.mime().startsWith("image/") && preview.width() != null) {
            if (pages.isEmpty()) {
                addPage(pages, JSON.createObjectNode(), 1, imageUrl);
            }
            for (JsonNode page : pages) {
                if (page.path("page").asInt() == 1) {
                    ((ObjectNode) page).put("width", preview.width()).put("height", preview.height());
                }
            }
        }
        return result;
    }

    private static void addPage(ArrayNode pages, JsonNode raw, int pageNo,
                                Function<ViewerHandler.ImageBlock, String> imageUrl) {
        String markdown = raw.path("document_content").asText();
        String decodedMarkdown = decodeHtmlEntities(markdown);
        ObjectNode page = pages.addObject().put("page", pageNo).put("markdown", markdown);
        ArrayNode blocks = page.putArray("blocks");
        for (JsonNode detail : raw.path("document_details")) {
            int index = blocks.size();
            String id = "page-" + pageNo + "-block-" + index;
            ObjectNode block = blocks.addObject().put("id", id);
            if ("Picture".equals(detail.path("type").asText())) {
                block.put("kind", "image").put("markdown", "");
                String label = detail.path("layout_label").asText();
                if (Set.of("header_image", "footer_image").contains(label)) block.put("layoutLabel", label);
                String path = imageUrl == null ? null : imageUrl.apply(new ViewerHandler.ImageBlock(
                        id, pageNo, index, detail.path("text").asText()));
                if (path != null && path.startsWith("/") && !path.startsWith("//") && !path.contains("\\")
                        && path.chars().noneMatch(Character::isISOControl)) {
                    block.putObject("image").put("url", path).put("alt", "图片");
                    String sourceUrl = detail.path("text").asText();
                    if (validPictureSource(sourceUrl) && decodedMarkdown.contains(sourceUrl)) {
                        ObjectNode images = page.withObject("imageMap");
                        images.put(sourceUrl, path);
                    }
                }
            } else {
                block.put("markdown", detail.path("text").asText());
            }
            addSources(block.putArray("sources"), detail.path("position"), id, pageNo);
        }
        if (blocks.isEmpty() && !page.path("markdown").asText().isEmpty()) {
            blocks.addObject().put("id", "page-" + pageNo + "-content")
                    .put("markdown", page.path("markdown").asText()).putArray("sources");
        }
    }

    private static boolean validPictureSource(String source) {
        if (source.isEmpty() || source.length() > 4096 || source.chars().anyMatch(c -> c <= 0x20 || c == 0x7f)) return false;
        try {
            URI uri = URI.create(source);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException ignored) { return false; }
    }

    private static String decodeHtmlEntities(String text) {
        Matcher matcher = HTML_ENTITY.matcher(text);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String replacement = null;
            if (matcher.group(2) != null) {
                replacement = switch (matcher.group(2).toLowerCase(java.util.Locale.ROOT)) {
                    case "amp" -> "&"; case "quot" -> "\""; case "apos" -> "'";
                    case "lt" -> "<"; case "gt" -> ">"; default -> null;
                };
            } else {
                try {
                    String numeric = matcher.group(1);
                    boolean hex = numeric.startsWith("x") || numeric.startsWith("X");
                    int code = Integer.parseInt(hex ? numeric.substring(1) : numeric, hex ? 16 : 10);
                    if (Character.isValidCodePoint(code) && code > 0 && (code < 0xd800 || code > 0xdfff)) {
                        replacement = new String(Character.toChars(code));
                    }
                } catch (IllegalArgumentException ignored) { }
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement == null ? matcher.group() : replacement));
        }
        return matcher.appendTail(result).toString();
    }

    private static void addField(ArrayNode container, JsonNode raw, String id) {
        if (!raw.isObject()) {
            return;
        }
        String name = raw.path("field_name").asText(raw.path("field_key").asText(id));
        ObjectNode field = container.addObject().put("id", id).put("name", name);
        ArrayNode values = field.putArray("values");
        JsonNode rawValues = raw.has("field_values") ? raw.path("field_values") : raw.path("field_value");
        if (rawValues.isArray()) {
            for (JsonNode rawValue : rawValues) {
                JsonNode fallback = rawValues.size() == 1 ? raw.path("references") : null;
                if (rawValue.isObject()) {
                    addValue(values, rawValue, id, fallback);
                } else if (rawValue.isValueNode()) {
                    addValue(values, JSON.createObjectNode().set("field_value", rawValue), id, fallback);
                }
            }
        } else if (rawValues.isValueNode()) {
            addValue(values, JSON.createObjectNode().set("field_value", rawValues), id, raw.path("references"));
        }

        ArrayNode rows = field.putArray("rows");
        JsonNode rawRows = raw.hasNonNull("table_values") ? raw.path("table_values") : rawValues;
        for (JsonNode rawRow : rawRows) {
            if (rawRow.isArray()) {
                String rowId = id + "-row-" + rows.size();
                ArrayNode cells = rows.addObject().put("id", rowId).putArray("cells");
                for (JsonNode rawCell : rawRow) {
                    addField(cells, rawCell, rowId + "-cell-" + cells.size());
                }
            }
        }
    }

    private static void addValue(ArrayNode values, JsonNode raw, String fieldId, JsonNode fieldRefs) {
        String valueId = fieldId + "-value-" + values.size();
        JsonNode text = raw.path("field_value");
        String rendered = text.isContainerNode() ? text.toString() : text.asText("");
        ObjectNode value = values.addObject().put("id", valueId).put("text", rendered);
        ArrayNode sources = value.putArray("sources");
        JsonNode refs = raw.path("references");
        JsonNode selected = refs.isEmpty() ? fieldRefs : refs;
        if (selected != null) {
            addSources(sources, selected, valueId, 0);
        }
    }

    private static void addSources(ArrayNode sources, JsonNode refs, String id, int defaultPage) {
        for (JsonNode ref : refs) {
            if (ref.isArray()) {
                addSources(sources, ref, id, defaultPage);
                continue;
            }
            int page = ref.path("page_no").asInt(ref.path("page_num").asInt(defaultPage));
            if (page < 1) {
                continue;
            }
            ObjectNode source = sources.addObject().put("id", id + "-source-" + sources.size()).put("page", page);
            ArrayNode points = JSON.createArrayNode();
            for (JsonNode point : ref.path("points")) {
                if (point.path("x").isNumber() && point.path("y").isNumber()) {
                    points.addArray().add(point.path("x").doubleValue()).add(point.path("y").doubleValue());
                }
            }
            if (points.size() >= 3 && points.size() == ref.path("points").size()) {
                source.put("coordinateSpace", "pixels").set("points", points);
            }
        }
    }
}
