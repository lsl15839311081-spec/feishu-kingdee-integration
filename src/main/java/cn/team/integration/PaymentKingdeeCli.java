package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Runs only the payment draft flow against the verified test tenant. */
public final class PaymentKingdeeCli {
    private PaymentKingdeeCli() {}

    public static void main(String[] args) {
        if (args.length == 1 && "--help".equals(args[0])) {
            usage();
            return;
        }
        var arguments = Arrays.asList(args);
        boolean dryRun = arguments.contains("--dry-run");
        var positional = arguments.stream().filter(arg -> !"--dry-run".equals(arg)).toList();
        if (positional.size() != 5 && positional.size() != 6) {
            usage();
            System.exit(2);
        }
        try {
            String configFile = System.getenv("KINGDEE_PAYMENT_CONFIG");
            if (configFile == null || configFile.isBlank()) {
                throw new IllegalArgumentException("Set KINGDEE_PAYMENT_CONFIG to the local payment configuration JSON");
            }
            var json = new ObjectMapper();
            var config = json.readTree(Path.of(configFile).toFile());
            String payeeCode = "-".equals(positional.get(3)) ? "" : positional.get(3);
            String billNumber = positional.size() == 6 ? positional.getLast() : null;
            String instanceCode = positional.get(0);
            var line = new RealPaymentKingdee.Line(positional.get(2), payeeCode,
                    new BigDecimal(positional.get(1)), instanceCode + "-1");
            var payment = new RealPaymentKingdee.Payment(instanceCode, List.of(line), positional.get(4), billNumber);
            var kingdee = new RealPaymentKingdee(null, json);
            if (dryRun) {
                var save = kingdee.saveRequest(payment, config);
                var query = kingdee.queryRequest("trdbillno", payment.source());
                writeDryRun(json, save, query);
                return;
            }
            var result = kingdee.run(payment, config,
                    request -> System.out.println("request=" + request));
            System.out.printf("number=%s type=%s id=%s billStatus=%s%n",
                    result.number(), result.type(), result.id(), result.billStatus());
            var row = result.readback();
            System.out.printf("billno=%s billstatus=%s trdbillno=%s approvalamount=%s%n",
                    row.billno(), row.billstatus(), row.trdbillno(), row.approvalamount().toPlainString());
        } catch (IOException invalid) {
            System.err.println("Payment failed: could not read configuration, write output, or access connection");
            System.exit(1);
        } catch (NumberFormatException invalid) {
            System.err.println("Payment failed: invalid amount");
            System.exit(1);
        } catch (Exception failure) {
            System.err.println("Payment failed: " + failure.getMessage());
            System.exit(1);
        }
    }

    private static void writeDryRun(ObjectMapper json, JsonNode save, JsonNode query) throws IOException {
        var writer = json.writerWithDefaultPrettyPrinter();
        var output = Files.createDirectories(Path.of("output"));
        var saveFile = output.resolve("payapply-save-request.json");
        var queryFile = output.resolve("payapply-query-request.json");
        String saveText = writer.writeValueAsString(save);
        String queryText = writer.writeValueAsString(query);
        Files.writeString(saveFile, saveText + System.lineSeparator());
        Files.writeString(queryFile, queryText + System.lineSeparator());

        var references = json.createObjectNode();
        var data = save.path("data");
        for (String prefix : List.of("applyorg", "settleorg", "payorg", "billtype", "paycurrency", "settlecurrency")) {
            var reference = references.putObject(prefix);
            data.properties().forEach(field -> {
                if (field.getKey().startsWith(prefix + "_")) {
                    reference.set(field.getKey().substring(prefix.length() + 1), field.getValue());
                }
            });
        }
        System.out.println(saveFile + System.lineSeparator() + saveText);
        System.out.println(queryFile + " (ap_payapply_query_trd)" + System.lineSeparator() + queryText);
        System.out.println("Kingdee reference data" + System.lineSeparator() + writer.writeValueAsString(references));
    }

    private static void usage() {
        System.out.println("Usage: payment-kingdee.ps1 [--dry-run] <instanceCode> <amount> <bos_user|bd_supplier> <payeeCode|-> <orgCode> [billNumber]");
        System.out.println("Set KINGDEE_PAYMENT_CONFIG to a local JSON file based on examples/payment-kingdee.example.json.");
    }
}
