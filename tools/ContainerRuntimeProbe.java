import java.nio.file.Files;
import java.sql.DriverManager;

/** Fail before copying the large fixture if the container cannot load SQLite JNI. */
public final class ContainerRuntimeProbe {
    public static void main(String[] args) throws Exception {
        var temporary = Files.createTempFile("lineage-probe-", ".tmp");
        Files.delete(temporary);
        Class.forName("org.sqlite.JDBC");
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT 1")) {
            if (!result.next() || result.getInt(1) != 1) {
                throw new AssertionError("SQLite probe failed");
            }
        }
        System.out.println("SQLite JNI and temporary directory verified");
    }
}
