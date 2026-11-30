package com.transithub.identity;

/**
 * What a user may do (ADR-0004). Permissions are granted only through
 * {@link Role}s; job titles and positions grant nothing.
 *
 * <p>Codes are stable identifiers, used in logs, audit and the
 * {@code allowedActions} the UI receives. Never rename a published code.
 */
public enum Permission {

    // Onboarding: registration work (Release 1 spec section 3)
    REGISTRATION_VIEW("registration.view"),
    REGISTRATION_VIEW_ALL("registration.view-all"),
    REGISTRATION_CAPTURE("registration.capture"),
    REGISTRATION_EDIT_DRAFT("registration.edit-draft"),
    REGISTRATION_SUBMIT("registration.submit"),
    REGISTRATION_WITHDRAW("registration.withdraw"),
    REGISTRATION_PROVIDE_INFORMATION("registration.provide-information"),
    REGISTRATION_ASSIGN_VERIFICATION("registration.assign-verification"),
    REGISTRATION_RESOLVE_SYNC_CONFLICT("registration.resolve-sync-conflict"),
    REGISTRATION_VERIFY("registration.verify"),
    REGISTRATION_REQUEST_INFORMATION("registration.request-information"),
    REGISTRATION_APPROVE("registration.approve"),
    REGISTRATION_REJECT("registration.reject"),

    // Companies
    COMPANY_VIEW("company.view"),
    /** Issue or reissue the first Company Administrator invitation (AC-R1-EST-06). */
    COMPANY_INVITE_ADMINISTRATOR("company.invite-administrator"),

    // Website enquiries (Contact form): read and mark resolved
    ENQUIRY_MANAGE("enquiry.manage"),

    // Platform administration
    PLATFORM_USER_MANAGE("platform-user.manage"),
    ROLE_ASSIGN("role.assign"),
    AUDIT_VIEW("audit.view"),

    // Release 2: a company's own staff and ticket office (company scope).
    COMPANY_USER_MANAGE("company-user.manage"),
    NETWORK_VIEW("network.view"),
    NETWORK_MANAGE("network.manage"),
    FARE_MANAGE("fare.manage"),
    TRIP_MANAGE("trip.manage"),
    TICKET_SELL("ticket.sell"),
    TICKET_CANCEL("ticket.cancel"),
    REFUND_APPROVE("refund.approve"),
    SHIFT_CONFIRM("shift.confirm"),
    SALES_VIEW("sales.view"),
    BOARDING_MANAGE("boarding.manage"),

    // Release 3: online sales (marketplace).
    /** Company: payout account, online-sales switch and cut-off (R3-5, R3-8). */
    ONLINE_SALES_MANAGE("online-sales.manage"),
    /** TransitHub: verify or reject a company's payout account (BP-03 K). */
    PAYOUT_VERIFY("payout.verify"),
    /** TransitHub: set a company's commission rate (R3-9). */
    COMMISSION_MANAGE("commission.manage");

    private final String code;

    Permission(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
