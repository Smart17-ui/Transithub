package com.transithub.operations.internal;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Timetables and trips (Release 2 §5.4). */
@RestController
class TripController {

    private final TripService trips;

    TripController(TripService trips) {
        this.trips = trips;
    }

    record TimetableRequest(@NotNull UUID routeId, @NotNull LocalTime departureTime, @NotEmpty Set<DayOfWeek> days,
                            @NotNull UUID busTypeId, @NotNull LocalDate validFrom, @Nullable LocalDate validUntil) {
    }

    record VersionRequest(@NotNull Long version) {
    }

    record ExtraTripRequest(@NotNull UUID routeId, @NotNull LocalDateTime departure, @NotNull UUID busTypeId) {
    }

    record BusRequest(@NotNull Long version, @NotNull UUID busId) {
    }

    record CancelRequest(@NotNull Long version, @NotBlank @Size(max = 2000) String reason) {
    }

    @GetMapping("/api/v1/timetables")
    List<TripService.Timetable> timetables() {
        return trips.timetables();
    }

    @PostMapping("/api/v1/timetables")
    ResponseEntity<TripService.Timetable> createTimetable(@Valid @RequestBody TimetableRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(trips.createTimetable(r.routeId(), r.departureTime(),
                r.days(), r.busTypeId(), r.validFrom(), r.validUntil()));
    }

    @PostMapping("/api/v1/timetables/{id}/end")
    TripService.Ended endTimetable(@PathVariable UUID id, @Valid @RequestBody VersionRequest r) {
        return trips.endTimetable(id, r.version());
    }

    /** Trips departing between two days (Zambia time), both included; at most 62 days. */
    @GetMapping("/api/v1/trips")
    List<TripService.TripSummary> trips(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                        @RequestParam(required = false) @Nullable UUID routeId) {
        if (to.isBefore(from) || from.plusDays(62).isBefore(to)) {
            throw new NetworkService.NetworkRuleException("Choose a period of at most two months.");
        }
        return trips.trips(from, to, routeId);
    }

    @PostMapping("/api/v1/trips")
    ResponseEntity<TripService.TripSummary> addExtraTrip(@Valid @RequestBody ExtraTripRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(trips.addExtraTrip(r.routeId(), r.departure(), r.busTypeId()));
    }

    @PostMapping("/api/v1/trips/{id}/bus")
    TripService.TripSummary assignBus(@PathVariable UUID id, @Valid @RequestBody BusRequest r) {
        return trips.assignBus(id, r.version(), r.busId());
    }

    @PostMapping("/api/v1/trips/{id}/cancellation")
    TripService.TripSummary cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest r) {
        return trips.cancelTrip(id, r.version(), r.reason());
    }

    @PostMapping("/api/v1/trips/{id}/departure")
    TripService.TripSummary depart(@PathVariable UUID id) {
        return trips.depart(id);
    }

    @ExceptionHandler(NetworkService.NetworkRuleException.class)
    ProblemDetail rule(NetworkService.NetworkRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(),
                NetworkController.NETWORK_RULE);
    }
}
