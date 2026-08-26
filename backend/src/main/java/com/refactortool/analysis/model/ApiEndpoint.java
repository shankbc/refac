package com.refactortool.analysis.model;

/** One HTTP-exposed method found on a {@code @RestController}/{@code @Controller}. */
public record ApiEndpoint(
        String httpMethod,
        String path,
        String controllerClass,
        String methodName
) {
}
