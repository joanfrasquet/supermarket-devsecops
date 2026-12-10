package com.joanfrasquet.supermarket.product;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

@Service
public class ProductService {

    private final ProductRepository repository;

    public ProductService(ProductRepository repository) {
        this.repository = repository;
    }

    public List<Product> findAll() {
        return repository.findAll();
    }

    public Product findById(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
    }

    public Product create(ProductRequest request) {
        Product product = new Product(request.name(), request.price(), request.stock(), request.category());
        return repository.save(product);
    }

    /** Rejects the change if the product was sold or edited since the client read it, so sold units do not come back. */
    @Transactional
    public Product update(Long id, ProductRequest request) {
        Product product = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
        if (!Objects.equals(request.version(), product.getVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Product has changed, load it again");
        }
        product.setName(request.name());
        product.setPrice(request.price());
        product.setStock(request.stock());
        product.setCategory(request.category());
        return repository.saveAndFlush(product); // flush, so the response has the new version
    }

    public void delete(Long id) {
        Product product = findById(id);
        repository.delete(product);
    }
}
