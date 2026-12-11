/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance with the
 * License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and include
 * the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
 * Header, with the fields enclosed by brackets [] replaced by your own identifying
 * information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2016 ForgeRock AS.
 * Portions Copyright 2026 3A Systems, LLC.
 */
package org.forgerock.openidm.selfservice.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.forgerock.json.JsonValue.*;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.forgerock.http.Client;
import org.forgerock.json.JsonValue;
import org.forgerock.json.resource.ActionRequest;
import org.forgerock.json.resource.BadRequestException;
import org.forgerock.json.resource.Connection;
import org.forgerock.json.resource.ConnectionFactory;
import org.forgerock.json.resource.CreateRequest;
import org.forgerock.json.resource.RequestHandler;
import org.forgerock.json.resource.Requests;
import org.forgerock.openidm.config.enhanced.EnhancedConfig;
import org.forgerock.openidm.idp.config.ProviderConfig;
import org.forgerock.openidm.idp.impl.IdentityProviderService;
import org.forgerock.openidm.osgi.ComponentContextUtil;
import org.forgerock.openidm.selfservice.stage.SocialUserDetailsConfig;
import org.forgerock.openidm.selfservice.stage.SocialUserDetailsStage;
import org.forgerock.selfservice.core.ProcessContext;
import org.forgerock.selfservice.core.ProgressStage;
import org.forgerock.selfservice.core.ProgressStageProvider;
import org.forgerock.selfservice.core.config.StageConfig;
import org.forgerock.selfservice.stages.registration.UserRegistrationConfig;
import org.forgerock.selfservice.stages.registration.UserRegistrationStage;
import org.forgerock.selfservice.stages.user.UserDetailsConfig;
import org.forgerock.selfservice.stages.user.UserDetailsStage;
import org.forgerock.services.context.Context;
import org.forgerock.services.context.RootContext;
import org.mockito.ArgumentCaptor;
import org.mockito.Matchers;
import org.osgi.framework.BundleContext;
import org.osgi.service.component.ComponentContext;
import org.testng.annotations.BeforeSuite;
import org.testng.annotations.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;

/**
 * Used to test SelfService.
 */
public class SelfServiceTest {

    private static final ObjectMapper OBJECT_MAPPER =
            new ObjectMapper()
                    .configure(JsonParser.Feature.ALLOW_COMMENTS, true)
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private ProviderConfig googleIdentityProvider;
    private JsonValue selfServiceRegistration;
    private JsonValue amendedSelfServiceRegistration;


    @BeforeSuite
    public void setUp() throws Exception {
        // identityProvider-google.json is a sample identityProvider configuration
        googleIdentityProvider = OBJECT_MAPPER.readValue(
                getClass().getResource("/identityProvider-google.json"), ProviderConfig.class);
        // selfservice-registration.json sample, simplified to only have one stage that is being bested here the
        // "userDetails" stage
        selfServiceRegistration = json(
                OBJECT_MAPPER.readValue(getClass().getResource("/selfservice-registration.json"), Map.class));
        // what the in-memory injected "userDetails" stage should look like
        amendedSelfServiceRegistration = json(
                OBJECT_MAPPER.readValue(getClass().getResource("/amended-selfservice-registration.json"), Map.class));
    }

    @Test
    public void testAmendConfig() throws Exception {
        // Mock of IdentityProviderService
        final IdentityProviderService identityProviderService = mock(IdentityProviderService.class);

        // Add the google provider to the list of provider configs
        final List<ProviderConfig> providerConfigs = new ArrayList<>();
        providerConfigs.add(googleIdentityProvider);

        // Whenever we call getIdentityProviders() return the test case configs
        when(identityProviderService.getIdentityProviders()).thenReturn(providerConfigs);

        // Set up the selfService object
        SelfService selfService = new SelfService();
        selfService.bindIdentityProviderService(identityProviderService);

        // when the listener is being registered to nothing for testing purposes
        doNothing().when(identityProviderService).registerIdentityProviderListener(selfService);

        // call the amendConfig which will modify the in memory version of selfServiceRegistration to
        // look like the amendedSelfServiceRegistration
        selfService.amendConfig(selfServiceRegistration);

        assertThat(selfServiceRegistration.isEqualTo(amendedSelfServiceRegistration)).isTrue();
    }

    @Test
    public void identityProviderConfigChangedShouldIgnoreChangeWithoutConfiguration() throws Exception {
        final IdentityProviderService identityProviderService = mock(IdentityProviderService.class);
        final SelfService selfService = new SelfService();
        selfService.bindIdentityProviderService(identityProviderService);

        // a provider change that arrives before activate or after deactivate has nothing to rebuild
        selfService.identityProviderConfigChanged();

        // the first call past the guard is the debug log argument
        verify(identityProviderService, never()).getIdentityProviders();
    }

    @Test
    public void identityProviderServiceBindAndUnbindShouldRebuild() throws Exception {
        final SelfService selfService = spy(new SelfService());
        doNothing().when(selfService).identityProviderConfigChanged();
        final IdentityProviderService first = mock(IdentityProviderService.class);
        final IdentityProviderService second = mock(IdentityProviderService.class);

        selfService.bindIdentityProviderService(first);
        verify(selfService, times(1)).identityProviderConfigChanged();

        // DS replaces a dynamic 0..1 reference by binding the new service before unbinding the old one
        selfService.bindIdentityProviderService(second);
        selfService.unbindIdentityProviderService(first);
        verify(selfService, times(2)).identityProviderConfigChanged();

        selfService.unbindIdentityProviderService(second);
        verify(selfService, times(3)).identityProviderConfigChanged();
    }

    @Test
    public void unbindIdentityProviderServiceShouldUnregisterListener() throws Exception {
        final IdentityProviderService identityProviderService = mock(IdentityProviderService.class);
        final SelfService selfService = new SelfService();
        final Hashtable<String, Object> properties = new Hashtable<>();
        properties.put(ComponentContextUtil.COMPONENT_NAME, SelfService.PID);
        final ComponentContext context = mock(ComponentContext.class);
        when(context.getProperties()).thenReturn(properties);
        final Field contextField = SelfService.class.getDeclaredField("context");
        contextField.setAccessible(true);
        contextField.set(selfService, context);

        selfService.bindIdentityProviderService(identityProviderService);
        selfService.unbindIdentityProviderService(identityProviderService);

        verify(identityProviderService).unregisterIdentityProviderListener(selfService);
    }

    @Test
    public void amendConfigShouldDropProvidersOfUnboundService() throws Exception {
        final IdentityProviderService identityProviderService = mock(IdentityProviderService.class);
        final List<ProviderConfig> providerConfigs = new ArrayList<>();
        providerConfigs.add(googleIdentityProvider);
        when(identityProviderService.getIdentityProviders()).thenReturn(providerConfigs);
        final JsonValue registration = selfServiceRegistration.copy();
        final SelfService selfService = new SelfService();

        selfService.bindIdentityProviderService(identityProviderService);
        selfService.amendConfig(registration);
        assertThat(registration.get("stageConfigs").get(0).get("providers").size()).isEqualTo(1);

        // the config is amended in place, so the providers of the unbound service must be replaced
        selfService.unbindIdentityProviderService(identityProviderService);
        // nothing was registered without a component context, so nothing may be unregistered
        verify(identityProviderService, never()).unregisterIdentityProviderListener(selfService);
        selfService.amendConfig(registration);
        assertThat(registration.get("stageConfigs").get(0).get("providers").size()).isEqualTo(0);
    }

    @Test
    public void failedActivationShouldLeaveNoConfigurationToRebuild() throws Exception {
        final SelfService selfService = spy(new SelfService());
        final EnhancedConfig enhancedConfig = mock(EnhancedConfig.class);
        when(enhancedConfig.getConfigurationAsJson(any(ComponentContext.class))).thenReturn(json(object()));
        // a blank factory PID fails activate after the configuration is read
        when(enhancedConfig.getConfigurationFactoryPid(any(ComponentContext.class))).thenReturn("");
        setField(selfService, "enhancedConfig", enhancedConfig);
        try {
            selfService.activate(mock(ComponentContext.class));
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // expected
        }

        // DS binds and unbinds the references of a component whose activation failed
        selfService.bindIdentityProviderService(mock(IdentityProviderService.class));

        verify(selfService, never()).amendConfig(any(JsonValue.class));
    }

    @Test
    public void failedActivationShouldUnregisterTheListener() throws Exception {
        final IdentityProviderService identityProviderService = mock(IdentityProviderService.class);
        final SelfService selfService = new SelfService();
        final EnhancedConfig enhancedConfig = mock(EnhancedConfig.class);
        when(enhancedConfig.getConfigurationAsJson(any(ComponentContext.class)))
                .thenReturn(selfServiceRegistration.copy());
        when(enhancedConfig.getConfigurationFactoryPid(any(ComponentContext.class))).thenReturn("registration");
        setField(selfService, "enhancedConfig", enhancedConfig);
        final Hashtable<String, Object> properties = new Hashtable<>();
        properties.put(ComponentContextUtil.COMPONENT_NAME, SelfService.PID);
        // no bundle context: activate fails after amendConfig has registered the listener
        final ComponentContext context = mock(ComponentContext.class);
        when(context.getProperties()).thenReturn(properties);

        selfService.bindIdentityProviderService(identityProviderService);
        try {
            selfService.activate(context);
            fail("Expected activate to fail");
        } catch (Exception e) {
            // expected
        }

        verify(identityProviderService).registerIdentityProviderListener(selfService);
        verify(identityProviderService).unregisterIdentityProviderListener(selfService);
    }

    /**
     * The process service is reached by anonymous callers, so the handler that gets published must
     * be the sanitized one. Published bare, it would accept idpData from the request and hand the
     * registrant a social profile object of their choosing.
     */
    @Test
    public void testProcessServiceIsPublishedBehindTheInputSanitizer() throws Exception {
        final BundleContext bundleContext = mock(BundleContext.class);
        final ComponentContext componentContext = mock(ComponentContext.class);
        when(componentContext.getBundleContext()).thenReturn(bundleContext);

        final RequestHandler processService = mock(RequestHandler.class);
        final SelfService selfService = new SelfService() {
            @Override
            RequestHandler newProcessService() {
                return processService;
            }
        };
        setField(selfService, "config", json(
                OBJECT_MAPPER.readValue(getClass().getResource("/selfservice-registration.json"), Map.class)));
        setField(selfService, "context", componentContext);

        selfService.identityProviderConfigChanged();

        final ArgumentCaptor<RequestHandler> published = ArgumentCaptor.forClass(RequestHandler.class);
        verify(bundleContext).registerService(eq(RequestHandler.class), published.capture(),
                Matchers.<Dictionary<String, ?>>any());
        assertThat(published.getValue()).isInstanceOf(SelfServiceInputSanitizer.class);

        // and what is published really does strip idpData before the process sees it
        final ActionRequest request = Requests.newActionRequest("", "submitRequirements")
                .setContent(json(object(field("input", object(field("user", object(
                        field("userName", "canary01"),
                        field("idpData", object(field("user", object(field("subject", "forged-01"))))))))))));
        published.getValue().handleAction(new RootContext(), request);

        final ArgumentCaptor<ActionRequest> seenByTheProcess = ArgumentCaptor.forClass(ActionRequest.class);
        verify(processService).handleAction(any(Context.class), seenByTheProcess.capture());
        final JsonValue user = seenByTheProcess.getValue().getContent().get("input").get("user");
        assertThat(user.isDefined("idpData")).isFalse();
        assertThat(user.get("userName").asString()).isEqualTo("canary01");
    }

    @Test(expectedExceptions = BadRequestException.class)
    public void userDetailsRejectsClientIdpData() throws Exception {
        final ProcessContext context = mock(ProcessContext.class);
        when(context.getInput()).thenReturn(json(object(field("user", object(
                field("mail", "reader@example.test"), field("idpData", object()))))));

        stage(new SelfService(), UserDetailsStage.class).advance(context,
                new UserDetailsConfig().setIdentityEmailField("mail"));
    }

    @Test
    public void userDetailsAcceptsOrdinaryRegistration() throws Exception {
        final ProcessContext context = mock(ProcessContext.class);
        when(context.getInput()).thenReturn(json(object(field("user", object(field("mail", "reader@example.test"))))));
        when(context.getState("user")).thenReturn(json(object()));

        stage(new SelfService(), UserDetailsStage.class).advance(context,
                new UserDetailsConfig().setIdentityEmailField("mail"));

        final ArgumentCaptor<JsonValue> user = ArgumentCaptor.forClass(JsonValue.class);
        verify(context).putState(eq("user"), user.capture());
        assertThat(user.getValue().get("mail").asString()).isEqualTo("reader@example.test");
        assertThat(user.getValue().isDefined("idpData")).isFalse();
    }

    @Test
    public void registrationRejectsUnverifiedIdpDataInExistingProcessState() throws Exception {
        final SelfService service = new SelfService();
        final ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
        when(connectionFactory.getConnection()).thenReturn(mock(Connection.class));
        setField(service, "connectionFactory", connectionFactory);
        final ProcessContext context = mock(ProcessContext.class);
        when(context.getState("user")).thenReturn(json(object(field("idpData", object()))));

        try {
            stage(service, UserRegistrationStage.class).advance(context,
                    new UserRegistrationConfig().setIdentityServiceUrl("managed/person"));
            fail("Expected unverified IdP data to be rejected");
        } catch (BadRequestException e) {
            verify(connectionFactory, never()).getConnection();
        }
    }

    @Test
    public void registrationUsesVerifiedIdpDataFromSocialUserDetails() throws Exception {
        final SelfService service = new SelfService();
        final ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
        final Connection connection = mock(Connection.class);
        when(connectionFactory.getConnection()).thenReturn(connection);
        setField(service, "connectionFactory", connectionFactory);
        final ProcessContext context = mock(ProcessContext.class);
        final RootContext requestContext = new RootContext();
        when(context.getRequestContext()).thenReturn(requestContext);
        final JsonValue verifiedIdpData = json(object(field("exampleProvider", object(field("subject", "example")))));
        when(context.getState("idpData")).thenReturn(verifiedIdpData);
        when(context.getState("user")).thenReturn(json(object(field("mail", "reader@example.test"))));
        when(context.getInput()).thenReturn(json(object(field("user", object(
                field("mail", "reader@example.test"), field("idpData", object()))))));

        stage(service, SocialUserDetailsStage.class).advance(context,
                new SocialUserDetailsConfig().setIdentityEmailField("mail"));
        stage(service, UserRegistrationStage.class).advance(context,
                new UserRegistrationConfig().setIdentityServiceUrl("managed/person"));

        final ArgumentCaptor<CreateRequest> request = ArgumentCaptor.forClass(CreateRequest.class);
        verify(connection).create(eq(requestContext), request.capture());
        assertThat(request.getValue().getContent().get("idpData").isEqualTo(verifiedIdpData)).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static ProgressStage<StageConfig> stage(final SelfService service, final Class<?> stageClass)
            throws Exception {
        final Method method = SelfService.class.getDeclaredMethod("newProgressStageProvider", Client.class);
        method.setAccessible(true);
        final ProgressStageProvider provider = (ProgressStageProvider) method.invoke(service, (Client) null);
        return provider.get((Class<? extends ProgressStage<StageConfig>>) stageClass);
    }

    private static void setField(final SelfService selfService, final String name, final Object value)
            throws Exception {
        final Field field = SelfService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(selfService, value);
    }
}
