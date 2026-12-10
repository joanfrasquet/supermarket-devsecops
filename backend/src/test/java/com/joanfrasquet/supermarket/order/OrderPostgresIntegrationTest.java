package com.joanfrasquet.supermarket.order;

import com.joanfrasquet.supermarket.product.Product;
import com.joanfrasquet.supermarket.product.ProductRepository;
import com.joanfrasquet.supermarket.product.ProductRequest;
import com.joanfrasquet.supermarket.product.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs against a real PostgreSQL started in Docker, the same version as docker-compose.yml.
 * Skipped when Docker is not available; it always runs in CI.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class OrderPostgresIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private OrderService orderService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductService productService;

    @Autowired
    private OrderRepository orderRepository;

    @Test
    void failedOrderLeavesStockAndOrdersUnchanged() {
        Product rice = productRepository.save(new Product("Rice 1kg", new BigDecimal("1.50"), 5, "Groceries"));
        Product oil = productRepository.save(new Product("Olive oil 1L", new BigDecimal("8.90"), 1, "Groceries"));
        long ordersBefore = orderRepository.count();

        // The first line fits in stock, the second does not: the whole order must be rolled back.
        OrderRequest request = new OrderRequest(List.of(
                new OrderRequest.Line(rice.getId(), 3),
                new OrderRequest.Line(oil.getId(), 2)));

        assertThatThrownBy(() -> orderService.create(request)).isInstanceOf(ResponseStatusException.class);

        assertThat(productRepository.findById(rice.getId()).orElseThrow().getStock()).isEqualTo(5);
        assertThat(productRepository.findById(oil.getId()).orElseThrow().getStock()).isEqualTo(1);
        assertThat(orderRepository.count()).isEqualTo(ordersBefore);
    }

    @Test
    void savedOrderCanBeReadBack() {
        Product rice = productRepository.save(new Product("Rice 1kg", new BigDecimal("1.50"), 5, "Groceries"));

        OrderResponse created = orderService.create(new OrderRequest(List.of(new OrderRequest.Line(rice.getId(), 2))));

        OrderResponse loaded = orderService.findById(created.id());
        assertThat(loaded.total()).isEqualByComparingTo("3.00");
        assertThat(loaded.lines()).extracting(OrderResponse.Line::productName).containsExactly("Rice 1kg");
        assertThat(productRepository.findById(rice.getId()).orElseThrow().getStock()).isEqualTo(3);
    }

    @Test
    void lastUnitIsSoldOnlyOnce() throws Exception {
        Product oil = productRepository.save(new Product("Olive oil 1L", new BigDecimal("8.90"), 1, "Groceries"));

        assertThat(placeAtOnce(20, i -> List.of(new OrderRequest.Line(oil.getId(), 1)))).isEqualTo(1);

        assertThat(stockOf(oil)).isZero();
    }

    @Test
    void ordersWithTheSameProductsInOppositeOrderDoNotBlockEachOther() throws Exception {
        Product rice = productRepository.save(new Product("Rice 1kg", new BigDecimal("1.50"), 20, "Groceries"));
        Product oil = productRepository.save(new Product("Olive oil 1L", new BigDecimal("8.90"), 20, "Groceries"));
        OrderRequest.Line riceLine = new OrderRequest.Line(rice.getId(), 1);
        OrderRequest.Line oilLine = new OrderRequest.Line(oil.getId(), 1);

        assertThat(placeAtOnce(20, i -> i % 2 == 0 ? List.of(riceLine, oilLine) : List.of(oilLine, riceLine)))
                .isEqualTo(20);

        assertThat(stockOf(rice)).isZero();
        assertThat(stockOf(oil)).isZero();
    }

    @Test
    void editingAProductDoesNotBringBackSoldUnits() {
        Product read = productRepository.save(new Product("Rice 1kg", new BigDecimal("1.50"), 5, "Groceries"));
        orderService.create(new OrderRequest(List.of(new OrderRequest.Line(read.getId(), 2))));

        // Someone opened the product before the sale and now saves a new price with the old stock
        assertThatThrownBy(() -> productService.update(read.getId(), newPrice(read)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThat(stockOf(read)).isEqualTo(3);

        Product updated = productService.update(read.getId(), newPrice(productService.findById(read.getId())));
        assertThat(updated.getPrice()).isEqualByComparingTo("1.70");
        assertThat(stockOf(read)).isEqualTo(3);

        // The returned version must be good for the next edit
        productService.update(read.getId(), newPrice(updated));
    }

    private static ProductRequest newPrice(Product p) {
        return new ProductRequest(p.getName(), new BigDecimal("1.70"), p.getStock(), p.getCategory(), p.getVersion());
    }

    private int stockOf(Product product) {
        return productRepository.findById(product.getId()).orElseThrow().getStock();
    }

    /** Sends the orders from different threads and returns how many were accepted. Only "no stock" may reject one. */
    private int placeAtOnce(int orders, IntFunction<List<OrderRequest.Line>> lines) throws Exception {
        int accepted = 0;
        try (var pool = Executors.newFixedThreadPool(orders)) {
            List<Callable<Boolean>> tasks = IntStream.range(0, orders).<Callable<Boolean>>mapToObj(i -> () -> {
                try {
                    orderService.create(new OrderRequest(lines.apply(i)));
                    return true;
                } catch (ResponseStatusException noStock) {
                    return false;
                }
            }).toList();
            for (Future<Boolean> result : pool.invokeAll(tasks)) {
                if (result.get()) accepted++;
            }
        }
        return accepted;
    }
}
