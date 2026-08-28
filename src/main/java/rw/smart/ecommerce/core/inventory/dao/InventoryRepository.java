package rw.smart.ecommerce.core.inventory.dao;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import rw.smart.ecommerce.core.inventory.model.Inventory;
import rw.smart.ecommerce.core.inventory.dao.projection.StockLevel;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    Optional<Inventory> findByProductId(Long productId);

    /**
     * Row lock taken while an order is being placed so two concurrent checkouts
     * cannot both read the same quantity and both decide there is enough stock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.product.id = :productId")
    Optional<Inventory> findByProductIdForUpdate(Long productId);

    /** One query for a whole page of products instead of one query per row. */
    @Query("SELECT i FROM Inventory i WHERE i.product.id IN :productIds")
    List<Inventory> findByProductIdIn(Collection<Long> productIds);

    /**
     * Conditional decrement: the {@code >=} guard makes "check stock" and
     * "reduce stock" a single atomic statement. A return of 0 means the stock was
     * insufficient, with no read-then-write race in between.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Inventory i SET i.quantity = i.quantity - :amount, i.lastUpdated = CURRENT_TIMESTAMP "
            + "WHERE i.product.id = :productId AND i.quantity >= :amount")
    int decrementQuantity(Long productId, int amount);

    /** Returns stock to the shelf when an order is cancelled. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Inventory i SET i.quantity = i.quantity + :amount, i.lastUpdated = CURRENT_TIMESTAMP "
            + "WHERE i.product.id = :productId")
    int incrementQuantity(Long productId, int amount);

    /**
     * The products from a given set that are at or below a reorder threshold.
     *
     * One statement for a whole basket, run inside the checkout transaction
     * immediately after the reservations. Cost in the ordinary case is an index
     * probe returning no rows.
     *
     * <h4>Why the check happens here and not in a listener</h4>
     *
     * The obvious alternative is to let the low-stock listener read the levels
     * itself. That would give the event executor a reason to hold a JDBC
     * connection, and the whole pool-sizing argument in {@code AsyncConfig}
     * rests on it never doing so. Reading the levels where a connection is
     * already held, then shipping scalars to the listener, keeps that promise
     * for the price of one extra indexed query per order.
     */
    @Query("SELECT p.id AS productId, p.name AS productName, i.quantity AS quantity "
            + "FROM Inventory i JOIN i.product p "
            + "WHERE p.id IN :productIds AND i.quantity <= :threshold")
    List<StockLevel> findLowStockAmong(Collection<Long> productIds, int threshold);

    void deleteByProductId(Long productId);
}
