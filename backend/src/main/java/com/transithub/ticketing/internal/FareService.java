package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fares and the refund policy (Release 2 §5.3, decisions R2-5 and R2-6).
 *
 * <p>A fare applies to one route, one ordered pair of stops and one passenger type, from
 * a date. Prices are never edited: a new price is a new fare with a later start date, so
 * the history stays and issued tickets keep what was paid (AC-R2-FAR-02).
 */
@Service
@Transactional
class FareService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    record Fare(int fromPosition, int toPosition, String passengerType, BigDecimal amount, LocalDate validFrom) {
    }

    record PairPrice(int fromPosition, int toPosition, BigDecimal adult, @Nullable BigDecimal child) {
    }

    record Band(int hoursBefore, int percent) {
    }

    record RefundPolicy(List<Band> bands, long version) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final TripDirectory trips;
    private final JsonMapper json;
    private final Clock clock;

    FareService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, TripDirectory trips, JsonMapper json,
                Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.trips = trips;
        this.json = json;
        this.clock = clock;
    }

    /** The fares that apply today, plus any already set for a later date. */
    @Transactional(readOnly = true)
    List<Fare> fares(UUID routeId) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("""
                SELECT f.from_position, f.to_position, f.passenger_type, f.amount_ngwee, f.valid_from
                  FROM fare f
                 WHERE f.route_id = :route
                   AND (f.valid_from > :today OR f.valid_from = (
                        SELECT max(g.valid_from) FROM fare g
                         WHERE g.route_id = f.route_id AND g.from_position = f.from_position
                           AND g.to_position = f.to_position AND g.passenger_type = f.passenger_type
                           AND g.valid_from <= :today))
                 ORDER BY f.from_position, f.to_position, f.passenger_type, f.valid_from
                """)
                .param("route", routeId).param("today", today())
                .query((rs, n) -> new Fare(rs.getInt("from_position"), rs.getInt("to_position"),
                        rs.getString("passenger_type"), Kwacha.of(rs.getLong("amount_ngwee")),
                        rs.getObject("valid_from", LocalDate.class)))
                .list();
    }

    /** Sets prices for several stop pairs of a route from one date (today or later). */
    List<Fare> setFares(UUID routeId, LocalDate validFrom, List<PairPrice> prices) {
        UUID companyId = authorization.requireInCompany(Permission.FARE_MANAGE);
        if (validFrom.isBefore(today())) {
            throw new TicketingRuleException("New prices start today or later.");
        }
        int stops = trips.routeStops(routeId).size();
        if (stops == 0) {
            throw new TicketingRuleException("Unknown route.");
        }
        String actor = actor();
        for (PairPrice price : prices) {
            if (price.fromPosition() < 0 || price.toPosition() <= price.fromPosition() || price.toPosition() >= stops) {
                throw new TicketingRuleException("Each fare goes from a stop to a later stop on the route.");
            }
            insert(companyId, routeId, price.fromPosition(), price.toPosition(), "ADULT", price.adult(), validFrom, actor);
            if (price.child() != null) {
                insert(companyId, routeId, price.fromPosition(), price.toPosition(), "CHILD", price.child(), validFrom, actor);
            }
        }
        audit.record("fare.set", "Route", routeId, companyId, null,
                Map.of("validFrom", validFrom.toString(), "pairs", prices.size()));
        return fares(routeId);
    }

    /** The price for a stretch today, if one is set (AC-R2-FAR-01). */
    Optional<Long> priceNgwee(UUID routeId, int from, int to, String passengerType) {
        return jdbc.sql("""
                SELECT amount_ngwee FROM fare
                 WHERE route_id = :route AND from_position = :from AND to_position = :to AND passenger_type = :type
                   AND valid_from <= :today
                 ORDER BY valid_from DESC LIMIT 1
                """)
                .param("route", routeId).param("from", from).param("to", to).param("type", passengerType)
                .param("today", today())
                .query(Long.class).optional();
    }

    @Transactional(readOnly = true)
    RefundPolicy refundPolicy() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return currentPolicy();
    }

    /** Bands by hours before departure, e.g. 24 h: 100 %, 2 h: 50 %; later than every band: nothing back. */
    RefundPolicy setRefundPolicy(List<Band> bands, long version) {
        UUID companyId = authorization.requireInCompany(Permission.FARE_MANAGE);
        for (Band band : bands) {
            if (band.hoursBefore() < 0 || band.percent() < 0 || band.percent() > 100) {
                throw new TicketingRuleException("Each rule needs hours of 0 or more and a percentage from 0 to 100.");
            }
        }
        List<Band> sorted = bands.stream().sorted(Comparator.comparingInt(Band::hoursBefore).reversed()).toList();
        String value = json.writeValueAsString(sorted);
        int changed = jdbc.sql("""
                INSERT INTO refund_policy (company_id, bands, updated_at, updated_by)
                VALUES (:c, CAST(:bands AS jsonb), :now, :by)
                ON CONFLICT (company_id) DO UPDATE
                   SET bands = EXCLUDED.bands, updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by,
                       version = refund_policy.version + 1
                 WHERE refund_policy.version = :version
                """)
                .param("c", companyId).param("bands", value).param("now", Timestamp.from(clock.instant()))
                .param("by", actor()).param("version", version).update();
        if (changed == 0) {
            throw new OptimisticLockingFailureException("Refund policy changed by someone else.");
        }
        audit.record("refund-policy.set", "RefundPolicy", companyId, companyId, null, Map.of("bands", sorted));
        return currentPolicy();
    }

    /** R2-6: the share of the price returned when a ticket is cancelled at {@code when}. */
    int refundPercent(Instant departureAt, Instant when) {
        return RefundBands.percent(currentPolicy().bands(), departureAt, when);
    }

    private RefundPolicy currentPolicy() {
        return jdbc.sql("SELECT bands::text AS bands, version FROM refund_policy")
                .query((rs, n) -> new RefundPolicy(json.readValue(rs.getString("bands"), new TypeReference<List<Band>>() { }),
                        rs.getLong("version")))
                .optional().orElse(new RefundPolicy(List.of(), -1));
    }

    private void insert(UUID companyId, UUID routeId, int from, int to, String type, BigDecimal amount, LocalDate validFrom,
                        String actor) {
        long ngwee = Kwacha.toNgwee(amount);
        if (ngwee <= 0) {
            throw new TicketingRuleException("A fare must be more than K0.");
        }
        jdbc.sql("""
                INSERT INTO fare (id, company_id, route_id, from_position, to_position, passenger_type, amount_ngwee,
                                  valid_from, created_at, created_by)
                VALUES (:id, :c, :route, :from, :to, :type, :amount, :validFrom, :now, :by)
                """)
                .param("id", UuidV7.generate()).param("c", companyId).param("route", routeId).param("from", from)
                .param("to", to).param("type", type).param("amount", ngwee).param("validFrom", validFrom)
                .param("now", Timestamp.from(clock.instant())).param("by", actor).update();
    }

    private String actor() {
        return authorization.currentUserId().map(UUID::toString).orElseThrow();
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(ZAMBIA));
    }
}
