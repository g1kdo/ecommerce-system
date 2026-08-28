package rw.smart.ecommerce.core.inventory.dao.projection;

/**
 * Stock on hand for one product, with just enough of the product to name it in a
 * warning.
 *
 * An interface projection rather than the {@code Inventory} entity: the caller
 * is a checkout that has already done its real work and wants three columns, and
 * loading a managed entity here would put it in the persistence context to be
 * dirty-checked at flush for no reason.
 */
public interface StockLevel {

    Long getProductId();

    String getProductName();

    int getQuantity();
}
