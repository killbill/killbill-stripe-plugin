/*
 * Copyright 2020-2022 Equinix, Inc
 * Copyright 2014-2022 The Billing Project, LLC
 *
 * The Billing Project licenses this file to you under the Apache License, version 2.0
 * (the "License"); you may not use this file except in compliance with the
 * License.  You may obtain a copy of the License at:
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.  See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package org.killbill.billing.plugin.stripe;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import org.killbill.billing.catalog.api.Currency;
import org.killbill.billing.payment.api.Payment;
import org.killbill.billing.payment.api.PaymentTransaction;
import org.killbill.billing.payment.api.PluginProperty;
import org.killbill.billing.payment.api.TransactionType;
import org.killbill.billing.payment.plugin.api.PaymentPluginApiException;
import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.killbill.billing.payment.plugin.api.PaymentTransactionInfoPlugin;
import org.killbill.billing.plugin.TestUtils;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.matching.UrlPathPattern;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.google.common.collect.ImmutableList;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Checks if the plugin could handle technical communication errors (strange responses, read/connect timeouts etc...) and map them to the correct PaymentPluginStatus.
 * <p/>
 * WireMock is used to create failure scenarios (toxiproxy will be used in the ruby ITs).
 * <p/>
 * Attention: If you have failing tests check first that you don't have a proxy configured (Charles, Fiddler, Burp etc...).
 */
public class TestStripePaymentPluginApiWithErrors extends TestBase {

    @BeforeMethod(groups = "slow")
    public void setupConfig() throws Exception {
        final Properties properties = new Properties();
        properties.put("org.killbill.billing.plugin.stripe.apiKey", "unused");
        properties.put("org.killbill.billing.plugin.stripe.apiBase", WireMockHelper.wireMockUri("/"));

        final StripeConfigProperties stripeConfigProperties = new StripeConfigProperties(properties, "");
        stripeConfigPropertiesConfigurationHandler.setDefaultConfigurable(stripeConfigProperties);
    }

    @Test(groups = "slow")
    public void testPurchaseConnectionException() throws Exception {
        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());
        final PaymentTransactionInfoPlugin result = stripePaymentPluginApi.purchasePayment(account.getId(),
                                                                                           payment.getId(),
                                                                                           purchaseTransaction.getId(),
                                                                                           kbPaymentMethodId,
                                                                                           purchaseTransaction.getAmount(),
                                                                                           purchaseTransaction.getCurrency(),
                                                                                           ImmutableList.of(),
                                                                                           context);

        assertEquals(result.getStatus(), PaymentPluginStatus.CANCELED);
        assertTrue(result.getGatewayError().startsWith("IOException during API request to Stripe (http://localhost:"));
        assertNull(result.getGatewayErrorCode());

        final List<PaymentTransactionInfoPlugin> results = stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context);
        assertEquals(results.size(), 1);
        assertEquals(results.get(0).getStatus(), PaymentPluginStatus.CANCELED);
        assertTrue(results.get(0).getGatewayError().startsWith("IOException during API request to Stripe (http://localhost:"));
        assertNull(results.get(0).getGatewayErrorCode());
    }

    @Test(groups = "slow")
    public void testPurchase500Error() throws Exception {
        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());

        final PaymentTransactionInfoPlugin result = WireMockHelper.doWithWireMock(new WithWireMock<>() {
            @Override
            public PaymentTransactionInfoPlugin execute(final WireMockServer server) throws PaymentPluginApiException {
                stubFor(any(anyUrl()).willReturn(serverError().withBody("{\n" +
                                                                        "  \"error\": {\n" +
                                                                        "    \"code\": \"parameter_unknown\",\n" +
                                                                        "    \"doc_url\": \"https://stripe.com/docs/error-codes/parameter-unknown\",\n" +
                                                                        "    \"message\": \"Received unknown parameter: foo\",\n" +
                                                                        "    \"param\": \"foo\",\n" +
                                                                        "    \"type\": \"invalid_request_error\"\n" +
                                                                        "  }\n" +
                                                                        "}")));

                return stripePaymentPluginApi.purchasePayment(account.getId(),
                                                              payment.getId(),
                                                              purchaseTransaction.getId(),
                                                              kbPaymentMethodId,
                                                              purchaseTransaction.getAmount(),
                                                              purchaseTransaction.getCurrency(),
                                                              ImmutableList.of(),
                                                              context);
            }
        });

        assertEquals(result.getStatus(), PaymentPluginStatus.UNDEFINED);
        assertEquals(result.getGatewayError(), "Received unknown parameter: foo");
        assertEquals(result.getGatewayErrorCode(), "parameter_unknown");

        final List<PaymentTransactionInfoPlugin> results = stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context);
        assertEquals(results.size(), 1);
        assertEquals(results.get(0).getStatus(), PaymentPluginStatus.UNDEFINED);
        assertEquals(results.get(0).getGatewayError(), "Received unknown parameter: foo");
        assertEquals(results.get(0).getGatewayErrorCode(), "parameter_unknown");
    }

    @Test(groups = "slow")
    public void testUnknownPurchaseNotCanceledWhileChargeSearchMayBeStale() throws Exception {
        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());

        final List<PaymentTransactionInfoPlugin> results = WireMockHelper.doWithWireMock(new WithWireMock<>() {
            @Override
            public List<PaymentTransactionInfoPlugin> execute(final WireMockServer server) throws PaymentPluginApiException {
                stubIdempotencyKeyInUseAndEmptyChargeSearch();

                final PaymentTransactionInfoPlugin result = purchase(payment, purchaseTransaction, kbPaymentMethodId);
                assertEquals(result.getStatus(), PaymentPluginStatus.UNDEFINED);
                assertEquals(result.getGatewayErrorCode(), "idempotency_key_in_use");

                // Same call as Kill Bill makes right after an UNKNOWN result: the charge isn't searchable yet
                clock.addDeltaFromReality(5 * 60 * 1000);
                final List<PaymentTransactionInfoPlugin> paymentInfo = stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context);
                verify(getRequestedFor(stripePath("charges/search")));
                return paymentInfo;
            }
        });

        // Canceling here would let Kill Bill retry the payment and charge the customer twice
        assertEquals(results.size(), 1);
        assertEquals(results.get(0).getStatus(), PaymentPluginStatus.UNDEFINED);
        assertEquals(results.get(0).getGatewayErrorCode(), "idempotency_key_in_use");
    }

    @Test(groups = "slow")
    public void testUnknownPurchaseCanceledOnceChargeSearchIsReliable() throws Exception {
        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());

        final List<PaymentTransactionInfoPlugin> results = WireMockHelper.doWithWireMock(new WithWireMock<>() {
            @Override
            public List<PaymentTransactionInfoPlugin> execute(final WireMockServer server) throws PaymentPluginApiException {
                stubIdempotencyKeyInUseAndEmptyChargeSearch();

                final PaymentTransactionInfoPlugin result = purchase(payment, purchaseTransaction, kbPaymentMethodId);
                assertEquals(result.getStatus(), PaymentPluginStatus.UNDEFINED);

                clock.addDeltaFromReality(61 * 60 * 1000);
                return stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context);
            }
        });

        assertEquals(results.size(), 1);
        assertEquals(results.get(0).getStatus(), PaymentPluginStatus.CANCELED);
    }

    @Test(groups = "slow")
    public void testUnknownPurchaseCancellationDelayIsConfigurable() throws Exception {
        final Properties properties = new Properties();
        properties.put("org.killbill.billing.plugin.stripe.apiKey", "unused");
        properties.put("org.killbill.billing.plugin.stripe.apiBase", WireMockHelper.wireMockUri("/"));
        properties.put("org.killbill.billing.plugin.stripe.unknownPaymentExpirationPeriod", "PT10m");
        stripeConfigPropertiesConfigurationHandler.setDefaultConfigurable(new StripeConfigProperties(properties, ""));

        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());

        WireMockHelper.doWithWireMock(new WithWireMock<>() {
            @Override
            public Void execute(final WireMockServer server) throws PaymentPluginApiException {
                stubIdempotencyKeyInUseAndEmptyChargeSearch();
                purchase(payment, purchaseTransaction, kbPaymentMethodId);

                clock.addDeltaFromReality(5 * 60 * 1000);
                assertEquals(stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context).get(0).getStatus(), PaymentPluginStatus.UNDEFINED);

                clock.addDeltaFromReality(6 * 60 * 1000);
                assertEquals(stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context).get(0).getStatus(), PaymentPluginStatus.CANCELED);
                return null;
            }
        });
    }

    @Test(groups = "slow")
    public void testUnknownPurchaseFixedOnceChargeIsSearchable() throws Exception {
        final UUID kbPaymentMethodId = UUID.randomUUID();
        dao.addPaymentMethod(account.getId(), kbPaymentMethodId, Collections.emptyMap(), "token", clock.getUTCNow(), context.getTenantId());

        final Payment payment = TestUtils.buildPayment(account.getId(), kbPaymentMethodId, Currency.EUR, killbillApi);
        final PaymentTransaction purchaseTransaction = TestUtils.buildPaymentTransaction(payment, TransactionType.PURCHASE, BigDecimal.TEN, payment.getCurrency());

        final List<PaymentTransactionInfoPlugin> results = WireMockHelper.doWithWireMock(new WithWireMock<>() {
            @Override
            public List<PaymentTransactionInfoPlugin> execute(final WireMockServer server) throws PaymentPluginApiException {
                stubIdempotencyKeyInUseAndEmptyChargeSearch();
                purchase(payment, purchaseTransaction, kbPaymentMethodId);

                clock.addDeltaFromReality(5 * 60 * 1000);
                assertEquals(stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context).get(0).getStatus(), PaymentPluginStatus.UNDEFINED);

                // The charge Stripe made during the lost request has become searchable
                final String charge = "{\"id\": \"ch_lost\", \"object\": \"charge\", \"amount\": 1000, \"currency\": \"eur\", \"created\": 1764590000, " +
                                      "\"paid\": true, \"status\": \"succeeded\", \"payment_intent\": \"pi_lost\", " +
                                      "\"metadata\": {\"kbTransactionId\": \"" + purchaseTransaction.getId() + "\"}}";
                stubFor(get(stripePath("charges/search")).willReturn(okJson("{\"object\": \"search_result\", \"data\": [" + charge + "], \"has_more\": false, \"url\": \"/v1/charges/search\"}")));
                stubFor(get(stripePath("payment_intents/pi_lost")).willReturn(okJson("{\"id\": \"pi_lost\", \"object\": \"payment_intent\", \"amount\": 1000, \"currency\": \"eur\", \"status\": \"succeeded\", " +
                                                                                             "\"charges\": {\"object\": \"list\", \"data\": [" + charge + "], \"has_more\": false, \"url\": \"/v1/charges?payment_intent=pi_lost\"}}")));

                clock.addDeltaFromReality(60 * 60 * 1000);
                return stripePaymentPluginApi.getPaymentInfo(account.getId(), payment.getId(), ImmutableList.<PluginProperty>of(), context);
            }
        });

        assertEquals(results.size(), 1);
        assertEquals(results.get(0).getStatus(), PaymentPluginStatus.PROCESSED);
        assertNull(results.get(0).getGatewayErrorCode());
    }

    private void stubIdempotencyKeyInUseAndEmptyChargeSearch() {
        stubFor(post(stripePath("payment_intents")).willReturn(aResponse().withStatus(409).withBody("{\n" +
                                                                                                            "  \"error\": {\n" +
                                                                                                            "    \"code\": \"idempotency_key_in_use\",\n" +
                                                                                                            "    \"message\": \"There is currently another in-progress request using this Idempotent Key (that probably means you submitted twice, and the other request is still going through).\",\n" +
                                                                                                            "    \"type\": \"invalid_request_error\"\n" +
                                                                                                            "  }\n" +
                                                                                                            "}")));
        stubFor(get(stripePath("charges/search")).willReturn(okJson("{\"object\": \"search_result\", \"data\": [], \"has_more\": false, \"url\": \"/v1/charges/search\"}")));
    }

    // apiBase ends with a slash, so Stripe requests arrive as //v1/...
    private static UrlPathPattern stripePath(final String path) {
        return urlPathMatching("/+v1/" + path);
    }

    private PaymentTransactionInfoPlugin purchase(final Payment payment, final PaymentTransaction purchaseTransaction, final UUID kbPaymentMethodId) throws PaymentPluginApiException {
        return stripePaymentPluginApi.purchasePayment(account.getId(),
                                                      payment.getId(),
                                                      purchaseTransaction.getId(),
                                                      kbPaymentMethodId,
                                                      purchaseTransaction.getAmount(),
                                                      purchaseTransaction.getCurrency(),
                                                      ImmutableList.of(),
                                                      context);
    }

    private interface WithWireMock<T> {

        T execute(WireMockServer server) throws Exception;
    }

    static class WireMockHelper {

        private static final WireMockHelper INSTANCE = new WireMockHelper();

        public static WireMockHelper instance() {
            return INSTANCE;
        }

        private int freePort = -1;

        private synchronized int getFreePort() throws IOException {
            if (freePort == -1) {
                freePort = findFreePort();
            }
            return freePort;
        }

        public static String wireMockUri(final String path) throws IOException {
            return "http://localhost:" + WireMockHelper.instance().getFreePort() + path;
        }

        public static <T> T doWithWireMock(final WithWireMock<T> command) throws Exception {
            final int wireMockPort = WireMockHelper.instance().getFreePort();
            final WireMockServer wireMockServer = new WireMockServer(WireMockConfiguration.wireMockConfig().port(wireMockPort));
            wireMockServer.start();
            WireMock.configureFor("localhost", wireMockPort);
            try {
                return command.execute(wireMockServer);
            } finally {
                wireMockServer.shutdown();
                while (wireMockServer.isRunning()) {
                    Thread.sleep(1);
                }
            }
        }
    }

    static int findFreePort() throws IOException {
        final ServerSocket serverSocket = new ServerSocket(0);
        final int freePort = serverSocket.getLocalPort();
        serverSocket.close();
        return freePort;
    }
}
