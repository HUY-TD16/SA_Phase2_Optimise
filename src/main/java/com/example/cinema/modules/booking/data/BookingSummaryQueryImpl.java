package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;

class BookingSummaryQueryImpl implements BookingSummaryQuery {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Page<BookingSummary> findAdminSummaries(
            BookingStatus status,
            UUID userId,
            UUID showtimeId,
            Pageable pageable
    ) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();

        CriteriaQuery<BookingSummary> dataQuery = cb.createQuery(BookingSummary.class);
        Root<BookingEntity> root = dataQuery.from(BookingEntity.class);
        dataQuery.select(cb.construct(
                BookingSummary.class,
                root.get("id"),
                root.get("bookingCode"),
                root.get("userId"),
                root.get("showtimeId"),
                root.get("status"),
                root.get("totalAmount"),
                root.get("paymentStatus"),
                root.get("createdAt"),
                root.get("cancelledAt")
        ));
        List<Predicate> dataPredicates = buildPredicates(cb, root, status, userId, showtimeId);
        if (!dataPredicates.isEmpty()) {
            dataQuery.where(dataPredicates.toArray(Predicate[]::new));
        }
        dataQuery.orderBy(cb.desc(root.get("createdAt")), cb.desc(root.get("id")));

        List<BookingSummary> items = entityManager.createQuery(dataQuery)
                .setFirstResult((int) pageable.getOffset())
                .setMaxResults(pageable.getPageSize())
                .getResultList();

        return PageableExecutionUtils.getPage(
                items,
                pageable,
                () -> countAdminSummaries(cb, status, userId, showtimeId)
        );
    }

    private long countAdminSummaries(
            CriteriaBuilder cb,
            BookingStatus status,
            UUID userId,
            UUID showtimeId
    ) {
        CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
        Root<BookingEntity> countRoot = countQuery.from(BookingEntity.class);
        countQuery.select(cb.count(countRoot));
        List<Predicate> countPredicates = buildPredicates(cb, countRoot, status, userId, showtimeId);
        if (!countPredicates.isEmpty()) {
            countQuery.where(countPredicates.toArray(Predicate[]::new));
        }
        return entityManager.createQuery(countQuery).getSingleResult();
    }

    private static List<Predicate> buildPredicates(
            CriteriaBuilder cb,
            Root<BookingEntity> root,
            BookingStatus status,
            UUID userId,
            UUID showtimeId
    ) {
        List<Predicate> predicates = new ArrayList<>();
        if (status != null) {
            predicates.add(cb.equal(root.get("status"), status));
        }
        if (userId != null) {
            predicates.add(cb.equal(root.get("userId"), userId));
        }
        if (showtimeId != null) {
            predicates.add(cb.equal(root.get("showtimeId"), showtimeId));
        }
        return predicates;
    }
}
