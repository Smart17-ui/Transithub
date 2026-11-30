package com.transithub.operations.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ConstraintViolationProblemMapper;
import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A company's stops, routes, buses and ticket offices (Release 2 §5.2). */
@RestController
@RequestMapping("/api/v1/network")
class NetworkController {

    static final String NETWORK_RULE = "network-rule";

    private final NetworkService network;

    NetworkController(NetworkService network) {
        this.network = network;
    }

    record StopRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 100) String town) {
    }

    record StopUpdate(@NotNull Long version, @NotBlank @Size(max = 100) String name,
                      @NotBlank @Size(max = 100) String town, boolean active) {
    }

    record RouteStopRequest(@NotNull UUID stopId, @Min(0) @Max(10_000) int minutesFromStart) {
    }

    record RouteRequest(@NotBlank @Size(max = 150) String name, @NotEmpty List<@Valid RouteStopRequest> stops) {
    }

    record ActiveUpdate(@NotNull Long version, boolean active) {
    }

    record PassengerIdUpdate(@NotNull Long version, boolean required) {
    }

    record BusTypeRequest(@NotBlank @Size(max = 100) String name, @Min(1) @Max(30) int seatRows,
                          @NotBlank @Size(max = 12) String seatColumns) {
    }

    record BusRequest(@NotBlank @Size(max = 20) String registrationNumber, @NotNull UUID busTypeId) {
    }

    record BusUpdate(@NotNull Long version, @NotNull UUID busTypeId, boolean active) {
    }

    record OfficeRequest(@NotBlank @Size(max = 100) String name, @NotNull UUID stopId) {
    }

    record OfficeUpdate(@NotNull Long version, @NotBlank @Size(max = 100) String name, @NotNull UUID stopId,
                        boolean active) {
    }

    @GetMapping("/stops")
    List<NetworkService.Stop> stops() {
        return network.stops();
    }

    @PostMapping("/stops")
    ResponseEntity<NetworkService.Stop> createStop(@Valid @RequestBody StopRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(network.createStop(r.name(), r.town()));
    }

    @PutMapping("/stops/{id}")
    NetworkService.Stop updateStop(@PathVariable UUID id, @Valid @RequestBody StopUpdate r) {
        return network.updateStop(id, r.version(), r.name(), r.town(), r.active());
    }

    @GetMapping("/routes")
    List<NetworkService.Route> routes() {
        return network.routes();
    }

    @PostMapping("/routes")
    ResponseEntity<NetworkService.Route> createRoute(@Valid @RequestBody RouteRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(network.createRoute(r.name(),
                r.stops().stream().map(s -> new NetworkService.NewRouteStop(s.stopId(), s.minutesFromStart())).toList()));
    }

    @PutMapping("/routes/{id}/active")
    NetworkService.Route setRouteActive(@PathVariable UUID id, @Valid @RequestBody ActiveUpdate r) {
        return network.setRouteActive(id, r.version(), r.active());
    }

    @PutMapping("/routes/{id}/passenger-id")
    NetworkService.Route setPassengerId(@PathVariable UUID id, @Valid @RequestBody PassengerIdUpdate r) {
        return network.setPassengerIdRequired(id, r.version(), r.required());
    }

    @GetMapping("/bus-types")
    List<NetworkService.BusType> busTypes() {
        return network.busTypes();
    }

    @PostMapping("/bus-types")
    ResponseEntity<NetworkService.BusType> createBusType(@Valid @RequestBody BusTypeRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(network.createBusType(r.name(), r.seatRows(), r.seatColumns()));
    }

    @GetMapping("/buses")
    List<NetworkService.Bus> buses() {
        return network.buses();
    }

    @PostMapping("/buses")
    ResponseEntity<NetworkService.Bus> createBus(@Valid @RequestBody BusRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(network.createBus(r.registrationNumber(), r.busTypeId()));
    }

    @PutMapping("/buses/{id}")
    NetworkService.Bus updateBus(@PathVariable UUID id, @Valid @RequestBody BusUpdate r) {
        return network.updateBus(id, r.version(), r.busTypeId(), r.active());
    }

    @GetMapping("/offices")
    List<NetworkService.Office> offices() {
        return network.offices();
    }

    @PostMapping("/offices")
    ResponseEntity<NetworkService.Office> createOffice(@Valid @RequestBody OfficeRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(network.createOffice(r.name(), r.stopId()));
    }

    @PutMapping("/offices/{id}")
    NetworkService.Office updateOffice(@PathVariable UUID id, @Valid @RequestBody OfficeUpdate r) {
        return network.updateOffice(id, r.version(), r.name(), r.stopId(), r.active());
    }

    @ExceptionHandler(NetworkService.NetworkRuleException.class)
    ProblemDetail rule(NetworkService.NetworkRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(), NETWORK_RULE);
    }

    /** Duplicate names and registration numbers, in plain words. */
    @Component
    static class Constraints implements ConstraintViolationProblemMapper {

        static final String ALREADY_EXISTS = "already-exists";

        @Override
        public Optional<ProblemDetail> map(String constraint) {
            String detail = switch (constraint) {
                case "uq_stop_name" -> "You already have a stop with this name.";
                case "uq_route_name" -> "You already have an active route with this name.";
                case "uq_bus_type_name" -> "You already have a bus type with this name.";
                case "uq_bus_registration" -> "A bus with this registration number is already on your fleet.";
                case "uq_ticket_office_name" -> "You already have a ticket office with this name.";
                default -> null;
            };
            return Optional.ofNullable(detail)
                    .map(d -> ProblemCodes.problem(HttpStatus.CONFLICT, "Already exists", d, ALREADY_EXISTS));
        }
    }
}
