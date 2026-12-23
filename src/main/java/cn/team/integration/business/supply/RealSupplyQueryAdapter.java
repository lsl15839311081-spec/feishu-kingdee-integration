package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;

/** Review draft: not registered as a Spring bean and not connected to any route or scheduled job. */
public final class RealSupplyQueryAdapter {
    /** Field names and value pointer must come from an actually verified API contract. */
    public record Contract(String path, Map<String,String> requestFields, String valuePointer, Map<String,String> responseFields) {
        public Contract(String path,Map<String,String> requestFields,String valuePointer) {
            this(path,requestFields,valuePointer,Map.of());
        }
        public Contract {
            if (path == null || !path.matches("/v2/[A-Za-z0-9_/-]+"))
                throw new IllegalArgumentException("Confirmed API path required");
            if (valuePointer == null || !valuePointer.startsWith("/") || valuePointer.contains("~"))
                throw new IllegalArgumentException("Confirmed scalar JSON pointer required");
            requestFields = Map.copyOf(requestFields);
            responseFields = responseFields==null?Map.of():Map.copyOf(responseFields);
            if (responseFields.values().stream().anyMatch(v->!v.startsWith("/") || v.equals("/")))
                throw new IllegalArgumentException("Confirmed response context pointers required");
            if (requestFields.values().stream().anyMatch(v -> v == null || v.isBlank()) ||
                    new HashSet<>(requestFields.values()).size() != requestFields.size())
                throw new IllegalArgumentException("Distinct confirmed request field names required");
        }
    }
    public record PriceQuery(String organization, String material, String unit, String currency, String effectiveDate) {}
    public record StockQuery(String organization, String warehouse, String material, String unit) {}
    public record Price(BigDecimal unitPrice, PriceQuery context, String source) {}
    public record Stock(BigDecimal availableQuantity, StockQuery context, String basis, String source) {}
    private final EnterpriseApiClient api;
    public RealSupplyQueryAdapter(EnterpriseApiClient api) { this.api = Objects.requireNonNull(api); }

    public Price price(Contract contract, PriceQuery query) throws Exception {
        java.time.LocalDate.parse(query.effectiveDate());
        var values = values("organization", query.organization(), "material", query.material(),
                "unit", query.unit(), "currency", query.currency(), "effectiveDate", query.effectiveDate());
        JsonNode response=api.queryKingdee(contract.path(), request(contract, values));
        verifyContext(contract,response,values);
        BigDecimal price = scalar(response, contract.valuePointer());
        if (price.signum() < 0) throw new IllegalStateException("API returned a negative price");
        return new Price(price, query, "KINGDEE_API");
    }
    public Stock available(Contract contract, StockQuery query) throws Exception {
        var values = values("organization", query.organization(), "warehouse", query.warehouse(),
                "material", query.material(), "unit", query.unit());
        JsonNode response=api.queryKingdee(contract.path(), request(contract, values));
        verifyContext(contract,response,values);
        BigDecimal available = scalar(response, contract.valuePointer());
        // Preserve actual negative ERP balances rather than replacing them with zero.
        return new Stock(available, query, "AVAILABLE_QUANTITY", "KINGDEE_API");
    }
    private static Map<String,String> values(String... pairs) {
        Map<String,String> values = new LinkedHashMap<>();
        for (int i=0;i<pairs.length;i+=2) {
            if (pairs[i+1] == null || pairs[i+1].isBlank()) throw new IllegalArgumentException("Missing " + pairs[i]);
            values.put(pairs[i], pairs[i+1]);
        }
        return values;
    }
    private static Map<String,String> request(Contract contract, Map<String,String> values) {
        if (!contract.requestFields().keySet().equals(values.keySet()))
            throw new IllegalArgumentException("API field binding incomplete or contains unexpected fields");
        Map<String,String> request = new LinkedHashMap<>();
        values.forEach((key,value) -> request.put(contract.requestFields().get(key), value));
        return request;
    }
    private static BigDecimal scalar(JsonNode response, String pointer) {
        if (response == null) throw new IllegalStateException("Empty API response");
        JsonNode value = response.at(pointer);
        if (!value.isNumber() && !value.isTextual()) throw new IllegalStateException("API numeric value missing or ambiguous");
        try { return new BigDecimal(value.asText()); }
        catch (NumberFormatException error) { throw new IllegalStateException("API numeric value invalid", error); }
    }
    private static void verifyContext(Contract contract,JsonNode response,Map<String,String> values) {
        if (response==null) throw new IllegalStateException("Empty API response");
        if (!contract.responseFields().isEmpty()) {
            if (!contract.responseFields().keySet().equals(values.keySet())) throw new IllegalArgumentException("API response context binding incomplete");
            for (var binding:contract.responseFields().entrySet())
                if (!values.get(binding.getKey()).equals(response.at(binding.getValue()).asText()))
                    throw new IllegalStateException("ERP response context mismatch: "+binding.getKey());
        }
    }
}
