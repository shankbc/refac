package com.refactortool.analysis;

import com.refactortool.analysis.model.AnalysisResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceAnalyzerTest {

    private final JavaSourceAnalyzer analyzer = new JavaSourceAnalyzer();

    /**
     * The fixture is written out at test time rather than checked into src/test/resources, so
     * this test doesn't depend on a persisted sample source tree.
     */
    @Test
    void analyzesFixtureMonolithStructure(@TempDir Path repoRoot) throws IOException {
        writeFixture(repoRoot);

        AnalysisResult result = analyzer.analyze(repoRoot, "test-monolith");

        assertThat(result.javaFilesScanned()).isEqualTo(12);

        assertThat(result.beans()).extracting("className").containsExactlyInAnyOrder(
                "OrderController", "OrderService", "OrderRepository",
                "CustomerController", "CustomerService", "CustomerRepository",
                "InventoryController", "InventoryService");

        assertThat(result.entities()).extracting("className")
                .containsExactlyInAnyOrder("Order", "OrderLine", "Customer", "InventoryItem");

        assertThat(result.apiEndpoints()).extracting("httpMethod", "path").contains(
                org.assertj.core.groups.Tuple.tuple("GET", "/orders/{id}"),
                org.assertj.core.groups.Tuple.tuple("POST", "/orders"),
                org.assertj.core.groups.Tuple.tuple("GET", "/customers/{id}"),
                org.assertj.core.groups.Tuple.tuple("POST", "/inventory/reserve"));

        assertThat(result.beanDependencies()).extracting("fromClass", "toClass").contains(
                org.assertj.core.groups.Tuple.tuple("OrderService", "OrderRepository"),
                org.assertj.core.groups.Tuple.tuple("OrderService", "InventoryService"),
                org.assertj.core.groups.Tuple.tuple("CustomerService", "CustomerRepository"));

        assertThat(result.entityRelations()).extracting("fromEntity", "toEntity", "relationType").contains(
                org.assertj.core.groups.Tuple.tuple("Order", "Customer", "ManyToOne"),
                org.assertj.core.groups.Tuple.tuple("Order", "OrderLine", "OneToMany"));
    }

    /**
     * Three packages (order/customer/inventory) with intentional cross-package coupling
     * (OrderService -> InventoryService) and JPA relations (Order -> Customer/OrderLine) —
     * enough surface to exercise every signal the analyzer extracts.
     */
    private void writeFixture(Path root) throws IOException {
        write(root, "order/Order.java", """
                package com.example.shop.order;

                import com.example.shop.customer.Customer;
                import jakarta.persistence.*;
                import java.util.List;

                @Entity
                @Table(name = "orders")
                public class Order {

                    @Id
                    private Long id;

                    @ManyToOne
                    private Customer customer;

                    @OneToMany
                    private List<OrderLine> lines;
                }
                """);

        write(root, "order/OrderLine.java", """
                package com.example.shop.order;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;

                @Entity
                public class OrderLine {

                    @Id
                    private Long id;

                    private String sku;
                    private int quantity;
                }
                """);

        write(root, "order/OrderRepository.java", """
                package com.example.shop.order;

                import org.springframework.stereotype.Repository;

                @Repository
                public class OrderRepository {

                    public Order findById(Long id) {
                        return null;
                    }
                }
                """);

        write(root, "order/OrderService.java", """
                package com.example.shop.order;

                import com.example.shop.inventory.InventoryService;
                import org.springframework.stereotype.Service;

                @Service
                public class OrderService {

                    private final OrderRepository orderRepository;
                    private final InventoryService inventoryService;

                    public OrderService(OrderRepository orderRepository, InventoryService inventoryService) {
                        this.orderRepository = orderRepository;
                        this.inventoryService = inventoryService;
                    }

                    public Order placeOrder(Long customerId) {
                        inventoryService.reserveStock();
                        return orderRepository.findById(customerId);
                    }
                }
                """);

        write(root, "order/OrderController.java", """
                package com.example.shop.order;

                import org.springframework.web.bind.annotation.*;

                @RestController
                @RequestMapping("/orders")
                public class OrderController {

                    private final OrderService orderService;

                    public OrderController(OrderService orderService) {
                        this.orderService = orderService;
                    }

                    @GetMapping("/{id}")
                    public Order getOrder(@PathVariable Long id) {
                        return orderService.placeOrder(id);
                    }

                    @PostMapping
                    public Order createOrder(@RequestParam Long customerId) {
                        return orderService.placeOrder(customerId);
                    }
                }
                """);

        write(root, "customer/Customer.java", """
                package com.example.shop.customer;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "customers")
                public class Customer {

                    @Id
                    private Long id;

                    private String name;
                }
                """);

        write(root, "customer/CustomerRepository.java", """
                package com.example.shop.customer;

                import org.springframework.stereotype.Repository;

                @Repository
                public class CustomerRepository {

                    public Customer findById(Long id) {
                        return null;
                    }
                }
                """);

        write(root, "customer/CustomerService.java", """
                package com.example.shop.customer;

                import org.springframework.stereotype.Service;

                @Service
                public class CustomerService {

                    private final CustomerRepository customerRepository;

                    public CustomerService(CustomerRepository customerRepository) {
                        this.customerRepository = customerRepository;
                    }

                    public Customer getCustomer(Long id) {
                        return customerRepository.findById(id);
                    }
                }
                """);

        write(root, "customer/CustomerController.java", """
                package com.example.shop.customer;

                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.PathVariable;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                @RequestMapping("/customers")
                public class CustomerController {

                    private final CustomerService customerService;

                    public CustomerController(CustomerService customerService) {
                        this.customerService = customerService;
                    }

                    @GetMapping("/{id}")
                    public Customer getCustomer(@PathVariable Long id) {
                        return customerService.getCustomer(id);
                    }
                }
                """);

        write(root, "inventory/InventoryItem.java", """
                package com.example.shop.inventory;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;

                @Entity
                public class InventoryItem {

                    @Id
                    private Long id;

                    private String sku;
                    private int quantityOnHand;
                }
                """);

        write(root, "inventory/InventoryService.java", """
                package com.example.shop.inventory;

                import org.springframework.stereotype.Service;

                @Service
                public class InventoryService {

                    public void reserveStock() {
                        // no-op for the test fixture
                    }
                }
                """);

        write(root, "inventory/InventoryController.java", """
                package com.example.shop.inventory;

                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                @RequestMapping("/inventory")
                public class InventoryController {

                    private final InventoryService inventoryService;

                    public InventoryController(InventoryService inventoryService) {
                        this.inventoryService = inventoryService;
                    }

                    @PostMapping("/reserve")
                    public void reserve() {
                        inventoryService.reserveStock();
                    }
                }
                """);
    }

    private void write(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
