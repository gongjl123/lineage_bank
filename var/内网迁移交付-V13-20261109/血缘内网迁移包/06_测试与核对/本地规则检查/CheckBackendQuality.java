import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Read-only AST inventory of screenshot rule patterns; not a Sonar scanner. */
public class CheckBackendQuality {
    record Finding(String rule, String file, long line, String detail) {}
    static final List<Finding> findings = new ArrayList<>();
    static final List<String> inventory = new ArrayList<>();
    static final List<String> diagnostics = new ArrayList<>();
    static final List<String> modules = List.of("val-api", "val-app", "val-common", "val-domain", "val-infrastructure", "val-start", "val-web");
    static final Set<String> statementKinds = Set.of("ASSERT", "BREAK", "CONTINUE", "DO_WHILE_LOOP", "ENHANCED_FOR_LOOP", "EXPRESSION_STATEMENT", "FOR_LOOP", "IF", "RETURN", "SWITCH", "SYNCHRONIZED", "THROW", "TRY", "VARIABLE", "WHILE_LOOP", "YIELD");
    static Path root;
    static SourcePositions positions;
    static final Map<String, Set<String>> projectFields = new HashMap<>();
    static final Map<String, String> projectParents = new HashMap<>();

    static String simple(String value) {
        return value.replaceAll("<.*", "").replaceAll(".*\\.", "");
    }
    static boolean logic(Tree node) {
        return node != null && (node.getKind() == Tree.Kind.CONDITIONAL_AND || node.getKind() == Tree.Kind.CONDITIONAL_OR);
    }
    static void operators(Tree node, Set<Tree.Kind> result) {
        if (logic(node)) {
            result.add(node.getKind());
            operators(((BinaryTree) node).getLeftOperand(), result);
            operators(((BinaryTree) node).getRightOperand(), result);
        }
    }
    static String inheritedOwner(String name, String field, Set<String> seen) {
        if (name == null || !seen.add(name)) return null;
        if (projectFields.getOrDefault(name, Set.of()).contains(field)) return name;
        if (projectParents.containsKey(name)) return inheritedOwner(projectParents.get(name), field, seen);
        for (String prefix : List.of("java.util.", "java.lang.", "java.io.", "java.util.concurrent.")) {
            try {
                for (Class<?> type = Class.forName(prefix + name); type != null; type = type.getSuperclass()) {
                    for (var member : type.getDeclaredFields()) {
                        if (member.getName().equals(field)) return type.getName();
                    }
                }
            } catch (ClassNotFoundException ignored) { }
        }
        return null;
    }
    static class Scan extends TreePathScanner<Void, Void> {
        final CompilationUnitTree unit;
        final String file;
        final Map<Long, List<String>> statements = new TreeMap<>();
        Scan(CompilationUnitTree unit) {
            this.unit = unit;
            file = root.relativize(Path.of(unit.getSourceFile().toUri())).toString().replace('\\', '/');
        }
        long line(Tree tree) {
            long pos = positions.getStartPosition(unit, tree);
            return pos < 0 ? -1 : unit.getLineMap().getLineNumber(pos);
        }
        void add(String rule, Tree tree, String detail) {
            findings.add(new Finding(rule, file, line(tree), detail.replaceAll("[\\t\\r\\n]+", " ")));
        }
        @Override public Void scan(Tree node, Void unused) {
            if (node != null && statementKinds.contains(node.getKind().name()) && getCurrentPath() != null) {
                Tree parent = getCurrentPath().getLeaf();
                boolean fieldOrParam = node instanceof VariableTree && !(parent instanceof BlockTree || parent instanceof CaseTree);
                boolean forPart = parent instanceof ForLoopTree loop && (loop.getInitializer().contains(node) || loop.getUpdate().contains(node));
                if (!fieldOrParam && !forPart) statements.computeIfAbsent(line(node), key -> new ArrayList<>()).add(node.getKind().name());
            }
            return super.scan(node, unused);
        }
        @Override public Void visitConditionalExpression(ConditionalExpressionTree node, Void unused) {
            TreePath parent = getCurrentPath().getParentPath();
            while (parent != null) {
                Tree ancestor = parent.getLeaf();
                if (ancestor instanceof ConditionalExpressionTree) {
                    add("S3358", node, "Nested conditional expression");
                    break;
                }
                if (ancestor instanceof LambdaExpressionTree || ancestor instanceof ClassTree || ancestor instanceof StatementTree || ancestor instanceof MethodTree) break;
                parent = parent.getParentPath();
            }
            return super.visitConditionalExpression(node, unused);
        }
        @Override public Void visitBinary(BinaryTree node, Void unused) {
            Tree parent = getCurrentPath().getParentPath().getLeaf();
            if (logic(node) && !logic(parent)) {
                Set<Tree.Kind> ops = new HashSet<>();
                operators(node, ops);
                if (ops.size() > 1) add("CheckLogic", node, "Mixed && and || without parentheses separating precedence");
            }
            return super.visitBinary(node, unused);
        }
        @Override public Void visitMethod(MethodTree node, Void unused) {
            String method = node.getName().toString();
            Set<String> annotations = node.getModifiers().getAnnotations().stream().map(a -> simple(a.getAnnotationType().toString())).collect(Collectors.toSet());
            if (node.getParameters().size() > 7) {
                boolean excluded = annotations.stream().anyMatch(a -> Set.of("Override", "Autowired", "Inject", "JsonCreator", "RequestMapping", "GetMapping", "PostMapping", "PutMapping", "PatchMapping", "DeleteMapping").contains(a));
                Tree parent = getCurrentPath().getParentPath().getLeaf();
                boolean recordMember = parent.getKind() == Tree.Kind.RECORD;
                boolean soleConstructor = method.equals("<init>") && parent instanceof ClassTree type && type.getMembers().stream().filter(m -> m instanceof MethodTree mt && mt.getName().contentEquals("<init>")).count() == 1;
                String rule = recordMember ? "S107_record_exemption" : excluded ? "S107_annotation_exemption" : "S107";
                add(rule, node, method + " has " + node.getParameters().size() + " parameters; annotations=" + annotations + "; soleConstructor=" + soleConstructor);
            }
            if (file.contains("/src/test/") && annotations.contains("Test")) {
                if (!method.matches("test[A-Z][a-zA-Z0-9]*")) add("S3578", node, method);
            }
            return super.visitMethod(node, unused);
        }
        @Override public Void visitClass(ClassTree node, Void unused) {
            if (node.getExtendsClause() != null) {
                for (Tree member : node.getMembers()) {
                    if (member instanceof VariableTree field) {
                        String owner = inheritedOwner(simple(node.getExtendsClause().toString()), field.getName().toString(), new HashSet<>());
                        if (owner != null) add("S2387_candidate", field, node.getSimpleName() + "." + field.getName() + " duplicates a field in " + owner);
                    }
                }
            }
            return super.visitClass(node, unused);
        }
        void finish() {
            for (var entry : statements.entrySet()) {
                if (entry.getValue().size() > 1) findings.add(new Finding("S122_candidate", file, entry.getKey(), entry.getValue().size() + " statement starts on line: " + entry.getValue()));
            }
        }
    }
    public static void main(String[] args) throws Exception {
        root = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]);
        Files.createDirectories(output);
        List<Path> paths = new ArrayList<>();
        for (String module : modules) {
            for (String scope : List.of("main", "test")) {
                Path directory = root.resolve(module + "/src/" + scope + "/java");
                if (Files.exists(directory)) {
                    try (var stream = Files.walk(directory)) {
                        paths.addAll(stream.filter(p -> p.toString().endsWith(".java")).sorted().toList());
                    }
                }
            }
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(collector, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, manager, collector, List.of("-proc:none", "--release", "17"), null, manager.getJavaFileObjectsFromPaths(paths));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            positions = Trees.instance(task).getSourcePositions();
            for (var unit : units) {
                new TreeScanner<Void, Void>() {
                    @Override public Void visitClass(ClassTree node, Void unused) {
                        String name = node.getSimpleName().toString();
                        projectFields.put(name, node.getMembers().stream().filter(m -> m instanceof VariableTree).map(m -> ((VariableTree)m).getName().toString()).collect(Collectors.toSet()));
                        if (node.getExtendsClause() != null) projectParents.put(name, simple(node.getExtendsClause().toString()));
                        return super.visitClass(node, unused);
                    }
                }.scan(unit, null);
            }
            for (var unit : units) {
                Scan scanner = new Scan(unit);
                inventory.add(scanner.file);
                scanner.scan(unit, null);
                scanner.finish();
            }
        }
        for (var diagnostic : collector.getDiagnostics()) diagnostics.add(diagnostic.toString());
        List<String> lines = new ArrayList<>(List.of("rule\tfile\tline\tdetail"));
        findings.sort(Comparator.comparing(Finding::rule).thenComparing(Finding::file).thenComparingLong(Finding::line));
        for (var finding : findings) lines.add(finding.rule() + "\t" + finding.file() + "\t" + finding.line() + "\t" + finding.detail());
        Files.write(output.resolve("findings.tsv"), lines, StandardCharsets.UTF_8);
        Files.write(output.resolve("inventory.txt"), inventory, StandardCharsets.UTF_8);
        Files.write(output.resolve("parse-diagnostics.txt"), diagnostics, StandardCharsets.UTF_8);
        System.out.println("Files=" + paths.size() + "; parseDiagnostics=" + diagnostics.size());
        findings.stream().collect(Collectors.groupingBy(Finding::rule, TreeMap::new, Collectors.counting())).forEach((key, value) -> System.out.println(key + "=" + value));
        boolean violation = findings.stream().anyMatch(finding -> !finding.rule().endsWith("_exemption"));
        if (violation || !diagnostics.isEmpty()) {
            System.exit(1);
        }
    }
}
