package com.refactortool.analysis.model;

/** A Spring-managed class: {@code @Service}, {@code @Component}, {@code @Repository}, or {@code @RestController}. */
public record BeanNode(
        String className,
        String packageName,
        String stereotype
) {
}
