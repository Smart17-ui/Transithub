package com.transithub.operations.internal;

import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ConstraintViolationProblemMapper;
import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The company's drivers (Release 4, R4-1) and who drives each trip. */
@RestController
class DriverController {

    private final DriverService drivers;
    private final TripService trips;

    DriverController(DriverService drivers, TripService trips) {
        this.drivers = drivers;
        this.trips = trips;
    }

    record DriverRequest(@NotBlank @Size(max = 30) String employeeNumber, @NotBlank @Size(max = 150) String fullName,
                         @NotBlank @Pattern(regexp = "^\\+?[0-9 ]{9,19}$", message = "Enter a phone number, e.g. 0977 123456") String phone,
                         @NotBlank @Size(max = 30) String licenceNumber, @NotBlank @Size(max = 10) String licenceClass,
                         @NotNull LocalDate licenceExpiresOn, @NotNull LocalDate psvExpiresOn) {

        DriverService.Details details() {
            return new DriverService.Details(fullName, phone, licenceNumber, licenceClass, licenceExpiresOn, psvExpiresOn);
        }
    }

    record DriverUpdate(@NotNull Long version, @NotBlank @Size(max = 150) String fullName,
                        @NotBlank @Pattern(regexp = "^\\+?[0-9 ]{9,19}$", message = "Enter a phone number, e.g. 0977 123456") String phone,
                        @NotBlank @Size(max = 30) String licenceNumber, @NotBlank @Size(max = 10) String licenceClass,
                        @NotNull LocalDate licenceExpiresOn, @NotNull LocalDate psvExpiresOn, boolean active) {
    }

    record DriverAssignment(@NotNull Long version, @NotNull UUID driverId) {
    }

    @GetMapping("/api/v1/drivers")
    List<DriverService.Driver> drivers() {
        return drivers.drivers();
    }

    @PostMapping("/api/v1/drivers")
    ResponseEntity<DriverService.Driver> add(@Valid @RequestBody DriverRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(drivers.addDriver(r.employeeNumber(), r.details()));
    }

    @PutMapping("/api/v1/drivers/{id}")
    DriverService.Driver update(@PathVariable UUID id, @Valid @RequestBody DriverUpdate r) {
        return drivers.updateDriver(id, r.version(), new DriverService.Details(r.fullName(), r.phone(), r.licenceNumber(),
                r.licenceClass(), r.licenceExpiresOn(), r.psvExpiresOn()), r.active());
    }

    @PostMapping("/api/v1/trips/{id}/driver")
    TripService.TripSummary assignDriver(@PathVariable UUID id, @Valid @RequestBody DriverAssignment r) {
        return trips.assignDriver(id, r.version(), r.driverId());
    }

    record ConductorAssignment(@NotNull Long version, @NotNull UUID conductorId) {
    }

    /** The company's conductors, to choose a trip's crew. */
    @GetMapping("/api/v1/conductors")
    List<TripService.Conductor> conductors() {
        return trips.conductors();
    }

    @PostMapping("/api/v1/trips/{id}/conductor")
    TripService.TripSummary assignConductor(@PathVariable UUID id, @Valid @RequestBody ConductorAssignment r) {
        return trips.assignConductor(id, r.version(), r.conductorId());
    }

    @ExceptionHandler(NetworkService.NetworkRuleException.class)
    ProblemDetail rule(NetworkService.NetworkRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(),
                NetworkController.NETWORK_RULE);
    }

    /** A second driver with the same employee number, in plain words. */
    @Component
    static class Constraints implements ConstraintViolationProblemMapper {

        @Override
        public Optional<ProblemDetail> map(String constraint) {
            return "uq_driver_employee_number".equals(constraint)
                    ? Optional.of(ProblemCodes.problem(HttpStatus.CONFLICT, "Already exists",
                            "You already have a driver with this employee number.", NetworkController.Constraints.ALREADY_EXISTS))
                    : Optional.empty();
        }
    }
}
