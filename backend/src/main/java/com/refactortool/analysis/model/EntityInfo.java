package com.refactortool.analysis.model;

/** A JPA {@code @Entity} class and the table it maps to. */
public record EntityInfo(
        String className,
        String packageName,
        String tableName
) {
}
