package com.refactortool.analysis;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.refactortool.analysis.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Deterministic, no-AI static analysis of a Java/Spring source tree using JavaParser.
 * Syntactic only (no symbol resolution against the target repo's own classpath), which is
 * enough to recover the signals this tool needs: API surface, bean dependency graph via
 * constructor/field injection, and the JPA entity/relation graph.
 */
@Component
public class JavaSourceAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(JavaSourceAnalyzer.class);

    private static final Set<String> HTTP_METHOD_ANNOTATIONS = Set.of(
            "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping");

    private static final Set<String> BEAN_STEREOTYPES = Set.of(
            "Service", "Component", "Repository", "RestController", "Controller");

    private static final Set<String> RELATION_ANNOTATIONS = Set.of(
            "OneToMany", "ManyToOne", "OneToOne", "ManyToMany");

    private static final Set<String> SKIP_DIR_NAMES = Set.of(
            "target", "build", "node_modules", ".git", "out", ".idea", ".mvn", "dist");

    public AnalysisResult analyze(Path repoRoot, String repoName) {
        List<Path> javaFiles = findJavaFiles(repoRoot);

        List<ApiEndpoint> endpoints = new ArrayList<>();
        List<BeanNode> beans = new ArrayList<>();
        List<BeanDependency> dependencies = new ArrayList<>();
        List<EntityInfo> entities = new ArrayList<>();
        List<EntityRelation> relations = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        JavaParser parser = new JavaParser(new ParserConfiguration());
        int scanned = 0;

        for (Path file : javaFiles) {
            Optional<CompilationUnit> cuOpt;
            try {
                cuOpt = parser.parse(file).getResult();
            } catch (IOException e) {
                warnings.add("Could not read " + repoRoot.relativize(file) + ": " + e.getMessage());
                continue;
            }
            if (cuOpt.isEmpty()) {
                warnings.add("Could not parse " + repoRoot.relativize(file) + " (syntax error or unsupported source level)");
                continue;
            }
            scanned++;
            CompilationUnit cu = cuOpt.get();
            String packageName = cu.getPackageDeclaration()
                    .map(pd -> pd.getName().asString())
                    .orElse("");

            for (ClassOrInterfaceDeclaration cls : cu.findAll(ClassOrInterfaceDeclaration.class)) {
                if (cls.isInterface()) continue;
                String className = cls.getNameAsString();

                String stereotype = findFirstAnnotation(cls, BEAN_STEREOTYPES);
                if (stereotype != null) {
                    beans.add(new BeanNode(className, packageName, stereotype));
                    dependencies.addAll(extractConstructorDependencies(cls, className));
                    dependencies.addAll(extractFieldInjectionDependencies(cls, className));
                }

                if (hasAnnotation(cls, "RestController") || hasAnnotation(cls, "Controller")) {
                    endpoints.addAll(extractEndpoints(cls, className));
                }

                if (hasAnnotation(cls, "Entity")) {
                    String tableName = extractTableName(cls).orElse(className);
                    entities.add(new EntityInfo(className, packageName, tableName));
                    relations.addAll(extractEntityRelations(cls, className));
                }
            }
        }

        log.info("Analyzed {} Java files under {} ({} beans, {} endpoints, {} entities)",
                scanned, repoRoot, beans.size(), endpoints.size(), entities.size());

        return new AnalysisResult(repoName, scanned, endpoints, beans, dependencies,
                entities, relations, List.of(), warnings, null);
    }

    private List<Path> findJavaFiles(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                    .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .filter(p -> {
                        for (Path part : root.relativize(p)) {
                            if (SKIP_DIR_NAMES.contains(part.toString())) return false;
                        }
                        return true;
                    })
                    .collect(Collectors.toList());
        } catch (IOException e) {
            throw new RuntimeException("Failed to walk repo source tree at " + root, e);
        }
    }

    // ---- annotation helpers -------------------------------------------------

    private boolean hasAnnotation(NodeWithAnnotations<?> node, String simpleName) {
        return node.getAnnotations().stream()
                .anyMatch(a -> a.getName().getIdentifier().equals(simpleName));
    }

    private String findFirstAnnotation(NodeWithAnnotations<?> node, Set<String> candidates) {
        for (AnnotationExpr a : node.getAnnotations()) {
            String name = a.getName().getIdentifier();
            if (candidates.contains(name)) return name;
        }
        return null;
    }

    private Optional<AnnotationExpr> getAnnotation(NodeWithAnnotations<?> node, String simpleName) {
        return node.getAnnotations().stream()
                .filter(a -> a.getName().getIdentifier().equals(simpleName))
                .findFirst();
    }

    /** Best-effort extraction of a string-valued annotation attribute ("value" or "path" or the single member). */
    private List<String> extractStringAttribute(AnnotationExpr annotation, String... attributeNames) {
        List<String> values = new ArrayList<>();
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            values.addAll(literalsOf(single.getMemberValue()));
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                for (String attr : attributeNames) {
                    if (pair.getNameAsString().equals(attr)) {
                        values.addAll(literalsOf(pair.getValue()));
                    }
                }
            }
        }
        return values;
    }

    private List<String> literalsOf(Expression expr) {
        if (expr instanceof StringLiteralExpr str) {
            return List.of(str.asString());
        } else if (expr instanceof ArrayInitializerExpr arr) {
            List<String> out = new ArrayList<>();
            for (Expression e : arr.getValues()) {
                if (e instanceof StringLiteralExpr s) out.add(s.asString());
            }
            return out;
        }
        return List.of();
    }

    // ---- REST endpoint extraction -------------------------------------------

    private List<ApiEndpoint> extractEndpoints(ClassOrInterfaceDeclaration cls, String className) {
        List<ApiEndpoint> result = new ArrayList<>();
        String basePath = getAnnotation(cls, "RequestMapping")
                .map(a -> extractStringAttribute(a, "value", "path"))
                .filter(l -> !l.isEmpty())
                .map(l -> l.get(0))
                .orElse("");

        for (MethodDeclaration method : cls.getMethods()) {
            for (AnnotationExpr ann : method.getAnnotations()) {
                String annName = ann.getName().getIdentifier();
                String httpMethod = null;
                List<String> paths;

                if (HTTP_METHOD_ANNOTATIONS.contains(annName)) {
                    httpMethod = annName.replace("Mapping", "").toUpperCase(Locale.ROOT);
                    paths = extractStringAttribute(ann, "value", "path");
                } else if (annName.equals("RequestMapping")) {
                    httpMethod = extractRequestMappingMethod(ann);
                    paths = extractStringAttribute(ann, "value", "path");
                } else {
                    continue;
                }

                if (paths.isEmpty()) paths = List.of("");
                for (String p : paths) {
                    String fullPath = joinPaths(basePath, p);
                    result.add(new ApiEndpoint(httpMethod, fullPath, className, method.getNameAsString()));
                }
            }
        }
        return result;
    }

    private String extractRequestMappingMethod(AnnotationExpr ann) {
        if (ann instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                if (pair.getNameAsString().equals("method")) {
                    String v = pair.getValue().toString();
                    return v.replaceAll(".*\\.", "").replace(",", "").trim();
                }
            }
        }
        return "GET";
    }

    private String joinPaths(String base, String sub) {
        String b = base == null ? "" : base.trim();
        String s = sub == null ? "" : sub.trim();
        if (b.isEmpty()) return s.isEmpty() ? "/" : s;
        if (s.isEmpty()) return b;
        String joined = (b.endsWith("/") ? b.substring(0, b.length() - 1) : b) + "/" +
                (s.startsWith("/") ? s.substring(1) : s);
        return joined;
    }

    // ---- bean dependency graph -----------------------------------------------

    private List<BeanDependency> extractConstructorDependencies(ClassOrInterfaceDeclaration cls, String className) {
        List<ConstructorDeclaration> ctors = cls.getConstructors();
        ConstructorDeclaration chosen = null;
        if (ctors.size() == 1) {
            chosen = ctors.get(0);
        } else if (ctors.size() > 1) {
            chosen = ctors.stream().filter(c -> hasAnnotation(c, "Autowired")).findFirst().orElse(null);
        }
        if (chosen == null) return List.of();

        List<BeanDependency> deps = new ArrayList<>();
        for (Parameter param : chosen.getParameters()) {
            String typeName = simpleTypeName(param.getType());
            if (typeName != null && !isJdkOrPrimitive(typeName)) {
                deps.add(new BeanDependency(className, typeName, "constructor"));
            }
        }
        return deps;
    }

    private List<BeanDependency> extractFieldInjectionDependencies(ClassOrInterfaceDeclaration cls, String className) {
        List<BeanDependency> deps = new ArrayList<>();
        for (FieldDeclaration field : cls.getFields()) {
            if (!hasAnnotation(field, "Autowired")) continue;
            String typeName = simpleTypeName(field.getElementType());
            if (typeName != null && !isJdkOrPrimitive(typeName)) {
                deps.add(new BeanDependency(className, typeName, "field"));
            }
        }
        return deps;
    }

    // ---- JPA entity relations --------------------------------------------------

    private Optional<String> extractTableName(ClassOrInterfaceDeclaration cls) {
        return getAnnotation(cls, "Table")
                .flatMap(a -> extractStringAttribute(a, "name").stream().findFirst());
    }

    private List<EntityRelation> extractEntityRelations(ClassOrInterfaceDeclaration cls, String className) {
        List<EntityRelation> relations = new ArrayList<>();
        for (FieldDeclaration field : cls.getFields()) {
            String relationType = findFirstAnnotation(field, RELATION_ANNOTATIONS);
            if (relationType == null) continue;

            String targetEntity = simpleTypeName(unwrapGeneric(field.getElementType()));
            String fieldName = field.getVariables().isEmpty() ? "" : field.getVariables().get(0).getNameAsString();
            if (targetEntity != null) {
                relations.add(new EntityRelation(className, targetEntity, relationType, fieldName));
            }
        }
        return relations;
    }

    private Type unwrapGeneric(Type type) {
        if (type instanceof ClassOrInterfaceType coit && coit.getTypeArguments().isPresent()
                && !coit.getTypeArguments().get().isEmpty()) {
            return coit.getTypeArguments().get().get(0);
        }
        return type;
    }

    private String simpleTypeName(Type type) {
        if (type == null) return null;
        String name = type.asString();
        int lt = name.indexOf('<');
        if (lt >= 0) name = name.substring(0, lt);
        int dot = name.lastIndexOf('.');
        if (dot >= 0) name = name.substring(dot + 1);
        return name.trim();
    }

    private static final Set<String> JDK_OR_PRIMITIVE = Set.of(
            "String", "int", "long", "double", "float", "boolean", "char", "byte", "short",
            "Integer", "Long", "Double", "Float", "Boolean", "Character", "Byte", "Short",
            "List", "Set", "Map", "Optional", "Object", "void");

    private boolean isJdkOrPrimitive(String typeName) {
        return JDK_OR_PRIMITIVE.contains(typeName);
    }
}
