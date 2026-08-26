package com.refactortool.analysis.model;

/**
 * A JPA relation ({@code @OneToMany}, {@code @ManyToOne}, {@code @OneToOne}, {@code @ManyToMany})
 * between two entities. Cross-cluster relations are the strongest signal that a proposed
 * service boundary is wrong (shared-table coupling).
 */
public record EntityRelation(
        String fromEntity,
        String toEntity,
        String relationType,
        String fieldName
) {
}
