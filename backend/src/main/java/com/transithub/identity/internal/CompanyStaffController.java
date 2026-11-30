package com.transithub.identity.internal;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.identity.IdentityProviderAdmin;
import com.transithub.identity.Role;
import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A company's own staff, managed by its Company Administrator (Release 2 §5.1). */
@RestController
@RequestMapping("/api/v1/company/staff")
class CompanyStaffController {

    private final CompanyStaffService staff;

    CompanyStaffController(CompanyStaffService staff) {
        this.staff = staff;
    }

    record AddRequest(@NotBlank @Email @Size(max = 254) String email,
                      @NotBlank @Size(max = 100) String firstName,
                      @NotBlank @Size(max = 100) String lastName,
                      @NotEmpty Set<Role> roles) {
    }

    record RoleRequest(@NotNull Role role) {
    }

    record ReasonRequest(@NotBlank @Size(max = 2000) String reason) {
    }

    @GetMapping
    List<CompanyStaffService.Member> list() {
        return staff.list();
    }

    @PostMapping
    ResponseEntity<CompanyStaffService.Added> add(@Valid @RequestBody AddRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(staff.add(request.email(), request.firstName(), request.lastName(), request.roles()));
    }

    @PostMapping("/{userId}/roles")
    ResponseEntity<Void> grant(@PathVariable UUID userId, @Valid @RequestBody RoleRequest request) {
        staff.grantRole(userId, request.role());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/roles/{role}/revocation")
    ResponseEntity<Void> revoke(@PathVariable UUID userId, @PathVariable Role role,
                                @Valid @RequestBody ReasonRequest request) {
        staff.revokeRole(userId, role, request.reason());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/removal")
    ResponseEntity<Void> remove(@PathVariable UUID userId, @Valid @RequestBody ReasonRequest request) {
        staff.remove(userId, request.reason());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/setup-email")
    ResponseEntity<Void> resendSetupEmail(@PathVariable UUID userId) {
        staff.resendSetupEmail(userId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(StaffManagementService.StaffRuleException.class)
    ProblemDetail staffRule(StaffManagementService.StaffRuleException exception) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", exception.getMessage(),
                StaffManagementController.STAFF_RULE);
    }

    @ExceptionHandler(IdentityProviderAdmin.UnavailableException.class)
    ProblemDetail unavailable(IdentityProviderAdmin.UnavailableException exception) {
        return ProblemCodes.problem(HttpStatus.SERVICE_UNAVAILABLE, "Sign-in service unavailable",
                exception.getMessage(), StaffManagementController.IDENTITY_PROVIDER_UNAVAILABLE);
    }
}
