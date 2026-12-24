package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;

/** Reads selected Feishu approval attachments without sharing application credentials. */
final class FinanceApprovalAttachments {
    private static final Set<String> TYPES = Set.of("attachment", "attachmentV2", "image", "imageV2");
    private static final int MAX_BYTES = 50 * 1024 * 1024;

    private FinanceApprovalAttachments() {}

    static List<String> textNumbers(JsonNode controls, JsonNode configuredIds) {
        if (!configuredIds.isArray()) return List.of();
        var ids = new LinkedHashSet<String>();
        for (JsonNode id : configuredIds) {
            if (!id.isTextual() || id.asText().isBlank()) throw new IllegalArgumentException("Invalid invoice control ID");
            ids.add(id.asText());
        }
        var numbers = new LinkedHashSet<String>();
        collectTextNumbers(controls, ids, numbers);
        return List.copyOf(numbers);
    }

    private static void collectTextNumbers(JsonNode controls, Set<String> ids, Set<String> numbers) {
        for (JsonNode control : controls) {
            JsonNode value = control.path("value");
            if (ids.contains(control.path("id").asText())) {
                if (value.isNull() || value.isMissingNode() || value.isTextual() && value.asText().isBlank()) continue;
                if (!value.isTextual()) throw new IllegalArgumentException("Invoice numbers must be text");
                for (String number : value.asText().strip().split("[\\s,，;；、]+")) {
                    if (!number.matches("[0-9]{8}|[0-9]{20}")) {
                        throw new IllegalArgumentException("Expected an 8- or 20-digit invoice number");
                    }
                    if (!numbers.add(number)) throw new RealFinanceKingdeeQueries.DuplicateInvoice();
                }
            } else if ("fieldList".equals(control.path("type").asText()) && value.isArray()) {
                for (JsonNode row : value) collectTextNumbers(row, ids, numbers);
            }
        }
    }

    static List<URI> links(JsonNode controls, Set<String> ids, Set<String> hosts) {
        var links = new ArrayList<URI>();
        collect(controls, ids, hosts, links);
        return List.copyOf(links);
    }

    static boolean hasValues(JsonNode controls, Set<String> ids) {
        for (JsonNode control : controls) {
            JsonNode value = control.path("value");
            if (ids.contains(control.path("id").asText()) && !value.isMissingNode() && !value.isNull()
                    && !(value.isContainerNode() && value.isEmpty())
                    && !(value.isTextual() && value.asText().isBlank())) return true;
            if ("fieldList".equals(control.path("type").asText()) && value.isArray()) {
                for (JsonNode row : value) {
                    if (hasValues(row, ids)) return true;
                }
            }
        }
        return false;
    }

    private static void collect(JsonNode controls, Set<String> ids, Set<String> hosts, List<URI> links) {
        for (JsonNode control : controls) {
            String type = control.path("type").asText();
            JsonNode value = control.path("value");
            if (ids.contains(control.path("id").asText())) {
                if (!TYPES.contains(type)) {
                    throw new IllegalArgumentException("Configured invoice control is not a Feishu attachment");
                }
                if (value.isArray()) {
                    for (JsonNode item : value) {
                        links.add(checkedLink(item.asText(), hosts));
                    }
                } else if (value.isTextual() && !value.asText().isBlank()) {
                    links.add(checkedLink(value.asText(), hosts));
                }
            } else if ("fieldList".equals(type) && value.isArray()) {
                for (JsonNode row : value) {
                    collect(row, ids, hosts, links);
                }
            }
        }
    }

    private static URI checkedLink(String value, Set<String> hosts) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid Feishu invoice attachment URL");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                || !hosts.contains(uri.getHost().toLowerCase(java.util.Locale.ROOT))
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IllegalArgumentException("Feishu invoice attachment host is not approved");
        }
        return uri;
    }

    static void download(URI uri, java.io.OutputStream output) throws IOException {
        var connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8_000);
        connection.setReadTimeout(10_000);
        try {
            int status = connection.getResponseCode();
            if (status != 200) {
                throw new IOException("Feishu invoice attachment download returned HTTP " + status);
            }
            String contentType = connection.getContentType();
            if (contentType != null && (contentType.startsWith("text/") || contentType.startsWith("application/json"))) {
                throw new IOException("Feishu invoice attachment returned a text response");
            }
            if (connection.getContentLengthLong() > MAX_BYTES) {
                throw new IOException("Feishu invoice attachment exceeds size limit");
            }
            try (var body = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
                int total = 0;
                int count;
                while ((count = body.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_BYTES || System.nanoTime() > deadline) {
                        throw new IOException("Feishu invoice attachment exceeds download limits");
                    }
                    output.write(buffer, 0, count);
                }
                if (total == 0 || (connection.getContentLengthLong() >= 0
                        && total != connection.getContentLengthLong())) {
                    throw new IOException("Feishu invoice attachment is empty or incomplete");
                }
            }
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("Feishu invoice attachment download timed out");
        } catch (IOException e) {
            // Do not propagate transport exceptions that can include the signed URL.
            if (e.getMessage() == null || !e.getMessage().startsWith("Feishu invoice attachment")) {
                throw new IOException("Feishu invoice attachment download failed");
            }
            throw e;
        } finally {
            connection.disconnect();
        }
    }
}
