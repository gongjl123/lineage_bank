import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.logging.log4j.LogManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Isolated Boot logging check: no application scanning, HTTP server or database. */
public class LoggingCompatibilityProbe {
    @Configuration(proxyBeanMethods = false)
    static class ProbeConfiguration { }

    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[0]);
        Map<String, Object> result = new LinkedHashMap<>();
        ObjectMapper mapper = new ObjectMapper();
        String mode = args.length > 3 ? args[3] : "candidate";
        Path logFile = args.length > 2 ? Path.of(args[2]) : run.resolve("probe.log");
        try {
            result.put("logger_factory", LoggerFactory.getILoggerFactory().getClass().getName());
            require("org.apache.logging.slf4j.Log4jLoggerFactory".equals(result.get("logger_factory")),
                    "Expected the SLF4J 2 Log4j provider");
            result.put("api_origin", origin(LogManager.class));
            result.put("core_origin", origin(org.apache.logging.log4j.core.LoggerContext.class));
            result.put("bridge_origin", origin(LoggerFactory.getILoggerFactory().getClass()));
            result.put("slf4j_origin", origin(LoggerFactory.class));
            SpringApplication app = new SpringApplication(ProbeConfiguration.class);
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setRegisterShutdownHook(false);
            app.setDefaultProperties(Map.of("logging.config", args.length > 1 ? args[1] : run.resolve("log4j2.xml").toUri().toString(),
                    "logging.file.path", run.resolve("logs").toString(),
                    "lineage.logging.max-file-size", "8KB", "lineage.logging.max-backups", "2",
                    "spring.main.banner-mode", "off", "spring.main.log-startup-info", "false"));
            try (var context = app.run()) {
                Logger logger = LoggerFactory.getLogger("com.icbc.val.probe");
                if ("standalone".equals(mode)) {
                    for (int i = 0; i < 40; i++) logger.info("PROBE_ROLLOVER {} {}", i, "x".repeat(1000));
                }
                logger.info("PROBE_CLASSIC {}", "中文");
                logger.atInfo().addKeyValue("probe_field", "field-value").log("PROBE_FLUENT");
                MDC.put("request", "request-value");
                require("request-value".equals(MDC.get("request")), "MDC map round trip");
                logger.info("PROBE_MDC request={}", MDC.get("request"));
                MDC.pushByKey("stack", "first");
                MDC.pushByKey("stack", "second");
                require("second".equals(MDC.popByKey("stack")), "MDC stack pop second");
                require("first".equals(MDC.popByKey("stack")), "MDC stack pop first");
                MDC.clear();
                logger.error("PROBE_EXCEPTION", new IllegalStateException("controlled-probe-error"));
                LogManager.getLogger("com.icbc.val.probe.direct").info("PROBE_LOG4J_API");
                if (!"candidate".equals(mode)) java.util.logging.Logger.getLogger("com.icbc.val.probe.jul").info("PROBE_JUL");
                logger.info("PROBE_OPERATION controlled-operation-marker");
                result.put("boot_logging_system", LoggingSystem.get(context.getClassLoader()).getClass().getName());
            }
            LogManager.shutdown();
            StringBuilder allLogs = new StringBuilder(Files.readString(logFile, StandardCharsets.UTF_8));
            if ("standalone".equals(mode)) {
                try (var files = Files.list(logFile.getParent())) {
                    var backups = files.filter(path -> path.getFileName().toString().matches("lineage\\.[0-9]+\\.log\\.gz")).toList();
                    require(!backups.isEmpty() && backups.size() <= 2, "Rollover and backup count bound");
                    for (Path backup : backups) {
                        try (var compressed = new GZIPInputStream(Files.newInputStream(backup))) {
                            allLogs.append(new String(compressed.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                    result.put("rollover_backups", backups.size());
                }
            }
            String log = allLogs.toString();
            for (String marker : new String[]{"PROBE_CLASSIC", "PROBE_FLUENT", "PROBE_MDC",
                    "PROBE_EXCEPTION", "PROBE_LOG4J_API", "PROBE_OPERATION"}) {
                require(log.split(marker, -1).length - 1 == 1, "Exactly one file event: " + marker);
            }
            require(log.contains("中文") && log.contains("request=request-value"), "UTF-8 and MDC in file");
            if ("candidate".equals(mode)) require(log.contains("field-value"), "Fluent key/value in file");
            else require(log.split("PROBE_JUL", -1).length - 1 == 1, "JUL reaches the file once");
            require(log.contains("java.lang.IllegalStateException: controlled-probe-error"), "Exception stack in file");
            result.put("verified", true);
            result.put("mode", mode);
            result.put("checks", "Boot initialization; classic/fluent logging; map/stack MDC; UTF-8; exception; controlled marker; shutdown flush; single file event");
        } catch (Throwable failure) {
            result.put("verified", false);
            result.put("failure_type", failure.getClass().getName());
            result.put("failure_message", String.valueOf(failure.getMessage()));
            failure.printStackTrace();
        } finally {
            mapper.writerWithDefaultPrettyPrinter().writeValue(run.resolve("result.json").toFile(), result);
        }
        if (!Boolean.TRUE.equals(result.get("verified"))) System.exit(1);
    }

    private static String origin(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation().toExternalForm();
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
