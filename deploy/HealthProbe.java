import java.net.HttpURLConnection;
import java.net.URI;

/** A JRE-only liveness probe; no shell, curl or application classpath required. */
public final class HealthProbe {
    public static void main(String[] args) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create("http://127.0.0.1:8770/api/live").toURL().openConnection();
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(2000);
        try { if (connection.getResponseCode() != 200) System.exit(1); }
        finally { connection.disconnect(); }
    }
}
