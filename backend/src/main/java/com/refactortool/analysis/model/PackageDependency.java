package com.refactortool.analysis.model;

/** A package-to-package dependency edge, as a cross-check against the bean-level graph. */
public record PackageDependency(
        String fromPackage,
        String toPackage
) {
}
