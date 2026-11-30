package com.transithub.shared.notification;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Secrets in messages (ticket links, invitations) never reach the log outside development. */
class SmsLogSecretsTest {

    @Test
    void ticketLinksAndInvitationTokensAreHiddenInTheLog() {
        assertThat(MessageChannels.hideSecrets("Tickets: https://transithub.zm/t/Ab3_x-9QzLm7 Show them when boarding."))
                .isEqualTo("Tickets: https://transithub.zm/t/[hidden] Show them when boarding.");
        assertThat(MessageChannels.hideSecrets("Open https://transithub.zm/invitation?token=xyz_123-AB"))
                .isEqualTo("Open https://transithub.zm/invitation?token=[hidden]");
        assertThat(MessageChannels.hideSecrets("Your TransitHub code: 048213 (booking BK7Q2M). Valid 10 minutes."))
                .isEqualTo("Your TransitHub code: [hidden] (booking BK7Q2M). Valid 10 minutes.");
        assertThat(MessageChannels.hideSecrets("Your seat is 14.")).isEqualTo("Your seat is 14.");
    }
}
