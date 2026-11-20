package com.questlearn.config;

import com.questlearn.email.EmailSender;
import com.questlearn.email.LogEmailSender;
import com.questlearn.email.ResendEmailSender;
import com.questlearn.email.SmtpEmailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.actuate.info.Info;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The provider choice is a safety boundary: a test profile must not pick up the
 * credentials in a developer's local {@code .env}.
 */
class EmailConfigTest {

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();

    @BeforeEach
    void registerMailSender() {
        beans.addBean("mailSender", mailSender);
    }

    @Test
    void aTestProfileTurnsAutoIntoTheLogFallbackEvenWhenSmtpIsConfigured() {
        EmailSender sender = resolve(profile("test"), "auto", "", "smtp.gmail.com", false);

        assertInstanceOf(LogEmailSender.class, sender);
    }

    @Test
    void aTestProfileRefusesAnExplicitRealTransportWithoutTheOptIn() {
        assertThrows(IllegalStateException.class,
                () -> resolve(profile("it"), "smtp", "", "smtp.gmail.com", false));
        assertThrows(IllegalStateException.class,
                () -> resolve(profile("e2e"), "resend", "re_test_key", "", false));
    }

    @Test
    void aTestProfileUsesARealTransportOnlyWithTheExplicitOptIn() {
        EmailSender sender = resolve(profile("e2e"), "smtp", "", "smtp.gmail.com", true);

        assertInstanceOf(SmtpEmailSender.class, sender);
    }

    @Test
    void productionAutoSelectionIsUnchanged() {
        assertInstanceOf(SmtpEmailSender.class,
                resolve(new MockEnvironment(), "auto", "", "smtp.gmail.com", false));
        assertInstanceOf(ResendEmailSender.class,
                resolve(new MockEnvironment(), "auto", "re_test_key", "smtp.gmail.com", false));
    }

    @Test
    void noConfiguredTransportFallsBackToTheLog() {
        assertInstanceOf(LogEmailSender.class,
                resolve(new MockEnvironment(), "auto", "", "", false));
        assertInstanceOf(LogEmailSender.class,
                resolve(profile("test"), "log", "", "smtp.gmail.com", false));
    }

    @Test
    void theInfoContributorReportsOnlyTheTwoSafetyFacts() {
        EmailSender sender = mock(EmailSender.class);
        when(sender.isDeliveryConfigured()).thenReturn(false);

        Info.Builder builder = new Info.Builder();
        new MailInfoContributor(sender, true).contribute(builder);

        assertEquals(Map.of("deliveryConfigured", false, "testRecipientsBlocked", true),
                builder.build().getDetails().get("mail"));
    }

    private static MockEnvironment profile(String name) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(name);
        return environment;
    }

    private EmailSender resolve(MockEnvironment environment,
                                String provider,
                                String resendKey,
                                String mailHost,
                                boolean allowRealDelivery) {
        return new EmailConfig().emailSender(
                provider,
                resendKey,
                "https://api.resend.com",
                mailHost,
                allowRealDelivery,
                beans.getBeanProvider(JavaMailSender.class),
                environment);
    }
}
