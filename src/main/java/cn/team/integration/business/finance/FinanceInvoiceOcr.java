package cn.team.integration.business.finance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

public final class FinanceInvoiceOcr {
    private FinanceInvoiceOcr() {}

    public static String recognizeImage(Path image, Path executable) throws IOException, InterruptedException {
        Path output = Files.createTempFile("finance-ocr-", ".txt");
        try {
            Process process = new ProcessBuilder(executable.toString(), image.toString(), "stdout",
                    "-l", "chi_sim+eng")
                    .redirectOutput(output.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    throw new IOException("Invoice image recognition timed out");
                }
                if (process.exitValue() != 0 || Files.size(output) > 128_000) {
                    throw new IOException("Invoice image recognition failed");
                }
                try {
                    return FinanceInvoices.extractNumber(Files.readString(output));
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invoice number needs manual confirmation");
                }
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly().waitFor();
                }
            }
        } finally {
            Files.deleteIfExists(output);
        }
    }
}
