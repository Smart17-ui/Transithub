package com.transithub.shared.notification;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * The words of each notification, in plain language (no internal codes), with a
 * link back to TransitHub. {@code sms} is the short form for phones.
 */
final class NotificationMessages {

    record Message(String subject, String body, String sms) {
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);
    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    private NotificationMessages() {
    }

    /**
     * @param token for an invitation only: the unsealed one-time token
     */
    static Message render(String template, Map<String, Object> p, String name, String appUrl, String token) {
        String app = appUrl.replaceAll("/+$", "");
        String reference = text(p, "reference");
        String hello = "Hello " + name + ",\n\n";
        String signOff = "\n\nTransitHub\nBus travel in Zambia, made simple.";

        return switch (template) {
            case "enquiry.received" -> new Message(
                    "New enquiry " + reference,
                    "A new enquiry (" + topic(text(p, "topic")) + ") arrived through the website.\n\n"
                            + "Open the Enquiries page to answer it: " + app + "/enquiries" + signOff,
                    "TransitHub: new enquiry " + reference + ".");
            case "registration.verification-assigned" -> new Message(
                    "Application " + reference + " is ready for you to check",
                    hello + "Application " + reference + " has been assigned to you for checking.\n\n"
                            + "Open it in TransitHub: " + app + signOff,
                    "TransitHub: application " + reference + " is assigned to you.");
            case "registration.information-requested" -> new Message(
                    "We need more information for your application " + reference,
                    hello + "To continue checking application " + reference + ", we need the following:\n\n"
                            + text(p, "description") + "\n\nPlease reply by " + day(text(p, "dueDate"))
                            + ". Sign in to answer and add any documents: " + app + signOff,
                    "TransitHub: we need more information for application " + reference + " by "
                            + day(text(p, "dueDate")) + ". Sign in: " + app);
            case "registration.information-provided" -> new Message(
                    "Information received for application " + reference,
                    hello + "The applicant has answered your request for application " + reference
                            + ". Checking can continue: " + app + signOff,
                    "TransitHub: information received for application " + reference + ".");
            case "registration.approved" -> new Message(
                    "Your application " + reference + " is approved",
                    hello + "Good news: application " + reference + " is approved. The company's TransitHub code is "
                            + text(p, "companyCode") + ".\n\nSign in to TransitHub: " + app + signOff,
                    "TransitHub: application " + reference + " is approved. Company code " + text(p, "companyCode") + ".");
            case "registration.rejected" -> new Message(
                    "Decision on your application " + reference,
                    hello + "We could not approve application " + reference + ".\n\nReasons: " + text(p, "reasons")
                            + "\n\nYou may appeal until " + day(text(p, "appealDeadline"))
                            + ". Contact our team to start an appeal, or apply again once the problem is fixed." + signOff,
                    "TransitHub: application " + reference + " was not approved. Sign in or contact us for the reasons.");
            case "company.administrator-invitation" -> {
                String link = app + "/invitation?token=" + token;
                yield new Message(
                        "Set up " + text(p, "companyName") + " on TransitHub",
                        hello + text(p, "companyName") + " is approved on TransitHub (company code "
                                + text(p, "companyCode") + "). You are invited to become its Company Administrator.\n\n"
                                + "Open this link, sign in or create your account, and accept:\n" + link
                                + "\n\nThe link works once and expires on " + day(text(p, "expiresAt")) + "." + signOff,
                        "TransitHub: set up " + text(p, "companyName") + ". Open " + link);
            }
            case "ticket.issued" -> new Message(
                    "Your ticket " + reference,
                    hello + text(p, "company") + ": " + text(p, "from") + " to " + text(p, "to") + ", "
                            + dayTime(text(p, "departsAt")) + ", seat " + text(p, "seat") + ", K" + text(p, "price")
                            + ".\nTicket " + reference + ". Show this message or your printed ticket when you board." + signOff,
                    text(p, "company") + " ticket " + reference + ": " + text(p, "from") + "-" + text(p, "to") + " "
                            + dayTime(text(p, "departsAt")) + " seat " + text(p, "seat") + " K" + text(p, "price")
                            + ". Show this when boarding.");
            case "ticket.trip-cancelled" -> new Message(
                    "Your trip is cancelled (ticket " + reference + ")",
                    hello + "We're sorry: the trip on ticket " + reference + " is cancelled (" + text(p, "reason")
                            + ").\nAt any of our ticket offices you can move to another trip free of charge or get your money back in full."
                            + signOff,
                    "Sorry, the trip on ticket " + reference + " is cancelled (" + text(p, "reason")
                            + "). Move to another trip free or get a full refund at our ticket office.");
            case "payout.submitted" -> new Message(
                    "Payout account to verify: " + text(p, "companyName"),
                    hello + text(p, "companyName") + " has added a payout account for online ticket sales. Check that it is in "
                            + "the company's or a director's name and verify or reject it: " + app + "/payout-accounts" + signOff,
                    "TransitHub: payout account to verify for " + text(p, "companyName") + ".");
            case "alert.refund-to-approve" -> new Message(
                    "A refund is waiting for your approval",
                    hello + "A refund of K" + text(p, "amount") + " (" + reference + ") is waiting for a supervisor's approval.\n\n"
                            + "Open Refunds and cash-ups: " + app + "/supervisor" + signOff,
                    "TransitHub: a K" + text(p, "amount") + " refund is waiting for approval.");
            case "alert.payment-unresolved" -> new Message(
                    "An online payment needs checking",
                    hello + "We asked " + text(p, "network") + " about a K" + text(p, "amount") + " payment for booking "
                            + reference + " for two days without a final answer, so we have stopped asking.\n\n"
                            + "Please check your " + text(p, "network") + " account statement. If the money arrived, "
                            + "contact the passenger and arrange their tickets or a refund.\n\n"
                            + "Open Refunds and cash-ups: " + app + "/supervisor" + signOff,
                    "TransitHub: a K" + text(p, "amount") + " online payment (" + reference + ") needs checking.");
            case "alert.cashup-to-check" -> new Message(
                    "A cash-up is waiting to be checked",
                    hello + "An agent at " + text(p, "office") + " has closed their shift. Their cash is waiting to be checked.\n\n"
                            + "Open Refunds and cash-ups: " + app + "/supervisor" + signOff,
                    "TransitHub: a cash-up at " + text(p, "office") + " is waiting to be checked.");
            case "booking.code" -> new Message(
                    "Your TransitHub code",
                    hello + "Your TransitHub code: " + token + " (booking " + reference + "). It works for "
                            + text(p, "minutes") + " minutes. Never share it: TransitHub staff will never ask for it." + signOff,
                    "Your TransitHub code: " + token + " (booking " + reference + "). Valid " + text(p, "minutes")
                            + " minutes. Never share it.");
            case "booking.paid" -> {
                // No names or phone numbers in the message: the link shows the tickets (BP-03 L).
                String link = app + "/t/" + token;
                String seats = text(p, "seats").equals("1") ? "1 seat" : text(p, "seats") + " seats";
                yield new Message(
                        "Your tickets for booking " + reference,
                        hello + text(p, "company") + ": " + text(p, "from") + " to " + text(p, "to") + ", "
                                + dayTime(text(p, "departsAt")) + ", " + seats + ". Booking " + reference + " is paid.\n\n"
                                + "Your tickets: " + link + "\nShow them, or this booking reference, when you board." + signOff,
                        text(p, "company") + " booking " + reference + " paid: " + text(p, "from") + "-" + text(p, "to") + " "
                                + dayTime(text(p, "departsAt")) + ", " + seats + ". Tickets: " + link);
            }
            case "booking.seats-changed" -> new Message(
                    "Your seats changed (booking " + reference + ")",
                    hello + "Your payment for booking " + reference + " arrived after your seats were released, so we gave you "
                            + "other seats on the same bus: " + text(p, "changes") + ". Your tickets are on their way." + signOff,
                    "TransitHub: your payment for " + reference + " came late, so your seats changed (" + text(p, "changes")
                            + "). Tickets follow.");
            case "booking.refund-due" -> new Message(
                    "Your money will be refunded (booking " + reference + ")",
                    hello + "Your payment of K" + text(p, "amount") + " for booking " + reference + " arrived after the seats "
                            + "were released, and the bus has no seats left. The bus company will refund the full amount to "
                            + "the number you paid from." + signOff,
                    "TransitHub: payment for " + reference + " came too late; the bus is full. K" + text(p, "amount")
                            + " will be refunded to the number you paid from.");
            case "payout.changed" -> new Message(
                    "Payout account changed for " + text(p, "companyName"),
                    hello + "The account that receives " + text(p, "companyName") + "'s online ticket money was just changed "
                            + "to a new " + methodLabel(text(p, "method")) + " account ending in " + text(p, "accountEnding")
                            + ".\n\nIf you or a colleague made this change, there is nothing to do: TransitHub will phone the "
                            + "company before accepting it, and online sales are paused until then.\n\n"
                            + "If you did NOT expect this change, contact TransitHub straight away and change your password."
                            + signOff,
                    "TransitHub: " + text(p, "companyName") + "'s payout account was changed (ending "
                            + text(p, "accountEnding") + "). Not you? Call TransitHub now.");
            case "payout.verified" -> new Message(
                    "Payout account verified for " + text(p, "companyName"),
                    hello + "TransitHub has verified the payout account of " + text(p, "companyName")
                            + ". You can now switch online sales on (or they continue if already on): " + app + "/online-sales"
                            + signOff,
                    "TransitHub: your payout account is verified. You can sell online: " + app + "/online-sales");
            case "payout.rejected" -> new Message(
                    "Payout account not accepted for " + text(p, "companyName"),
                    hello + "We could not accept the payout account of " + text(p, "companyName") + ".\n\nReason: "
                            + text(p, "reason") + "\n\nPlease add a corrected account: " + app + "/online-sales" + signOff,
                    "TransitHub: your payout account was not accepted. See why and add a corrected one: " + app
                            + "/online-sales");
            case "account.unused-warning" -> new Message(
                    "Your TransitHub account will be closed on " + day(text(p, "closesOn")),
                    hello + "You created a TransitHub account but have not started an application for a bus company.\n\n"
                            + "To protect your personal data, we close accounts that are not used. Yours will be closed on "
                            + day(text(p, "closesOn")) + ".\n\nTo keep it, sign in and start your application: " + app
                            + "\n\nIf you don't need the account, you don't have to do anything." + signOff,
                    "TransitHub: your unused account will be closed on " + day(text(p, "closesOn"))
                            + ". To keep it, sign in and start an application: " + app);
            default -> new Message("Update from TransitHub",
                    hello + "There is an update for you in TransitHub: " + app + signOff,
                    "TransitHub: there is an update for you. " + app);
        };
    }

    private static String methodLabel(String method) {
        return switch (method) {
            case "MTN_MOMO" -> "MTN MoMo";
            case "AIRTEL_MONEY" -> "Airtel Money";
            case "ZAMTEL_MONEY" -> "Zamtel Money";
            default -> "bank";
        };
    }

    private static String text(Map<String, Object> p, String key) {
        Object value = p.get(key);
        return value == null ? "" : value.toString();
    }

    /** "2026-12-05" or an instant, as "5 December 2026". */
    private static String day(String value) {
        if (value.isBlank()) {
            return "";
        }
        try {
            return value.length() == 10 ? LocalDate.parse(value).format(DAY) : Instant.parse(value).atZone(ZAMBIA).format(DAY);
        } catch (RuntimeException e) {
            return value;
        }
    }

    /** An instant as "Sat 29 Nov, 06:00" in Zambia time. */
    private static String dayTime(String value) {
        try {
            return Instant.parse(value).atZone(ZAMBIA).format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH));
        } catch (RuntimeException e) {
            return value;
        }
    }

    private static String topic(String code) {
        return switch (code) {
            case "COMPANY_REGISTRATION" -> "registering a company";
            case "TRAVEL" -> "travelling";
            case "PARTNERSHIP" -> "partnership";
            default -> "other";
        };
    }
}
