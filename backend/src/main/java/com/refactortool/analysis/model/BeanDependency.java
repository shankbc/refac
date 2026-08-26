package com.refactortool.analysis.model;

/** A constructor-injection (or {@code @Autowired} field) edge between two beans. */
public record BeanDependency(
        String fromClass,
        String toClass,
        String injectionKind
) {
}
