import java.lang.instrument.Instrumentation;

/** Test-only shallow-size access. Never packaged in the application. */
public final class GraphFootprintAgent {
    static Instrumentation instrumentation;
    public static void premain(String ignored, Instrumentation value) { instrumentation = value; }
}
