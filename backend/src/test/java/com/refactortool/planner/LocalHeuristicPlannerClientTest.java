package com.refactortool.planner;

import com.refactortool.analysis.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LocalHeuristicPlannerClientTest {

    private final LocalHeuristicPlannerClient planner = new LocalHeuristicPlannerClient();

    @Test
    void flagsCrossClusterCouplingAndOrdersMigrationSequence() {
        AnalysisResult result = new AnalysisResult(
                "test-monolith",
                10,
                List.of(new ApiEndpoint("GET", "/orders/{id}", "OrderController", "getOrder")),
                List.of(
                        new BeanNode("OrderService", "com.example.shop.order", "Service"),
                        new BeanNode("OrderRepository", "com.example.shop.order", "Repository"),
                        new BeanNode("InventoryService", "com.example.shop.inventory", "Service"),
                        new BeanNode("CustomerService", "com.example.shop.customer", "Service"),
                        new BeanNode("CustomerRepository", "com.example.shop.customer", "Repository")
                ),
                List.of(
                        new BeanDependency("OrderService", "OrderRepository", "constructor"),
                        new BeanDependency("OrderService", "InventoryService", "constructor"),
                        new BeanDependency("CustomerService", "CustomerRepository", "constructor")
                ),
                List.of(
                        new EntityInfo("Order", "com.example.shop.order", "orders"),
                        new EntityInfo("Customer", "com.example.shop.customer", "customers")
                ),
                List.of(new EntityRelation("Order", "Customer", "ManyToOne", "customer")),
                List.of(),
                List.of(),
                null
        );

        String report = planner.generateRefactorPlan(result, "Prefer event-driven communication");

        assertThat(report).contains("order-service", "inventory-service", "customer-service");
        assertThat(report).contains("Cross-cluster bean dependencies");
        assertThat(report).contains("OrderService` --[constructor]--> `InventoryService`");
        assertThat(report).contains("Shared-table / entity-relation risk");
        assertThat(report).contains("Order` --[ManyToOne customer]--> `Customer`");
        assertThat(report).contains("Prefer event-driven communication");
    }
}
