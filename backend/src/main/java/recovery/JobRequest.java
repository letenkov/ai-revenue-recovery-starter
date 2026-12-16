package recovery;

import java.io.IOException;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

import static recovery.Snapshot.*;

final class JobRequest {
    enum Kind { IMPORT, RUN, INVESTIGATE }
    record Run(String period, String snapshotId) {}

    static Run run(byte[] bytes) {
        require(bytes.length <= 16_384, "RUN_SIZE");
        try {
            var json = JSON.readTree(decode(bytes));
            require(json != null && json.isObject() && json.size() == 2
                    && json.path("period").isTextual() && json.path("snapshotId").isTextual(), "RUN_REQUEST");
            String period = json.get("period").textValue();
            String id = json.get("snapshotId").textValue();
            require(period.matches("[0-9]{4}-[0-9]{2}") && !id.isBlank() && !id.contains("\0"), "RUN_REQUEST");
            YearMonth.parse(period);
            return new Run(period, id);
        } catch (IOException | DateTimeException e) {
            throw new Csv.Invalid("RUN_REQUEST", 0);
        }
    }

    // ZipFile validates the central directory. Entry names never become filesystem paths.
    static Snapshot unpack(byte[] bytes, String tenant) throws IOException {
        require(bytes.length > 0 && bytes.length <= LIMIT, "ZIP_SIZE");
        var archive = Files.createTempFile("rr-import-", ".zip");
        try {
            Files.write(archive, bytes);
            try (var zip = new ZipFile(archive.toFile())) {
                require(zip.size() <= 2048, "ZIP_ENTRIES");
                var files = new TreeMap<String,byte[]>();
                var entries = zip.entries();
                int remaining = 100_000_000;
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.equals("contracts/") && entry.getSize() == 0) continue;
                    if (!name.equals(MANIFEST)) checkName(name);
                    require(!name.contains("\0") && !files.containsKey(name), "ZIP_ENTRY");
                    int limit = Math.min(remaining, LIMIT);
                    require(entry.getSize() >= 0 && entry.getSize() <= limit, "FILE_SIZE");
                    try (var stream = zip.getInputStream(entry)) {
                        byte[] data = stream.readNBytes(limit + 1);
                        CRC32 crc = new CRC32();
                        crc.update(data);
                        require(data.length == entry.getSize() && crc.getValue() == entry.getCrc(), "ZIP_DATA");
                        remaining -= data.length;
                        files.put(name, data);
                    }
                }
                return parse(files, tenant);
            } catch (java.util.zip.ZipException e) {
                throw new Csv.Invalid("ZIP_DATA", 0);
            }
        } finally {
            Files.deleteIfExists(archive);
        }
    }
}
