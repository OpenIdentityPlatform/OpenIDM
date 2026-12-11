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
 * Copyright 2015-2016 ForgeRock AS.
 * Portions Copyright 2024-2026 3A Systems, LLC.
 */
package org.forgerock.openidm.selfservice.impl;

import static org.forgerock.http.handler.HttpClientHandler.OPTION_LOADER;
import static org.forgerock.json.resource.ResourcePath.resourcePath;
import static org.forgerock.openidm.core.ServerConstants.SELF_SERVICE_CERT_ALIAS;
import static org.forgerock.openidm.idp.impl.ProviderConfigMapper.providerEnabled;
import static org.forgerock.selfservice.stages.CommonStateFields.USER_FIELD;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.security.Key;
import java.util.Collections;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import com.google.common.collect.FluentIterable;
import org.forgerock.http.Client;
import org.forgerock.http.HttpApplicationException;
import org.forgerock.http.apache.async.AsyncHttpClientProvider;
import org.forgerock.http.handler.HttpClientHandler;
import org.forgerock.http.spi.Loader;
import org.forgerock.json.JsonValue;
import org.forgerock.json.jose.jws.SigningManager;
import org.forgerock.json.jose.jws.handlers.SigningHandler;
import org.forgerock.json.resource.BadRequestException;
import org.forgerock.json.resource.ConnectionFactory;
import org.forgerock.json.resource.RequestHandler;
import org.forgerock.json.resource.ResourceException;
import org.forgerock.openidm.config.enhanced.EnhancedConfig;
import org.forgerock.openidm.core.IdentityServer;
import org.forgerock.openidm.core.ServerConstants;
import org.forgerock.openidm.keystore.SharedKeyService;
import org.forgerock.openidm.idp.config.ProviderConfig;
import org.forgerock.openidm.idp.impl.IdentityProviderListener;
import org.forgerock.openidm.idp.impl.IdentityProviderService;
import org.forgerock.openidm.idp.impl.IdentityProviderServiceException;
import org.forgerock.openidm.idp.impl.ProviderConfigMapper;
import org.forgerock.openidm.osgi.ComponentContextUtil;
import org.forgerock.openidm.selfservice.stage.SocialUserDetailsConfig;
import org.forgerock.selfservice.core.ProcessContext;
import org.forgerock.selfservice.core.ProcessStore;
import org.forgerock.selfservice.core.ProgressStage;
import org.forgerock.selfservice.core.ProgressStageProvider;
import org.forgerock.selfservice.core.StageResponse;
import org.forgerock.selfservice.core.config.StageConfig;
import org.forgerock.selfservice.core.config.StageConfigException;
import org.forgerock.selfservice.core.snapshot.SnapshotTokenConfig;
import org.forgerock.selfservice.core.snapshot.SnapshotTokenHandler;
import org.forgerock.selfservice.core.snapshot.SnapshotTokenHandlerFactory;
import org.forgerock.selfservice.json.JsonAnonymousProcessServiceBuilder;
import org.forgerock.selfservice.stages.registration.UserRegistrationStage;
import org.forgerock.selfservice.stages.tokenhandlers.JwtTokenHandler;
import org.forgerock.selfservice.stages.tokenhandlers.JwtTokenHandlerConfig;
import org.forgerock.selfservice.stages.user.UserDetailsStage;
import org.forgerock.util.Options;
import org.forgerock.util.encode.Base64;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.ComponentContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.propertytypes.ServiceDescription;
import org.osgi.service.component.propertytypes.ServiceVendor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This service supports self-registration, password reset, and forgotten username
 * per the Commons Self-Service stage configuration.
 */
@Component(
        name = SelfService.PID,
        immediate = true,
        configurationPolicy = ConfigurationPolicy.REQUIRE)
@ServiceVendor(ServerConstants.SERVER_VENDOR_NAME)
@ServiceDescription("OpenIDM SelfService Service")
public class SelfService implements IdentityProviderListener {
    static final String PID = "org.forgerock.openidm.selfservice";

    private static final Logger LOGGER = LoggerFactory.getLogger(SelfService.class);

    /** the boot.properties property for the self-service shared key alias */
    private static final String SHARED_KEY_PROPERTY = "openidm.config.crypto.selfservice.sharedkey.alias";

    /** the default self-service shared key alias */
    private static final String DEFAULT_SHARED_KEY_ALIAS = "openidm-selfservice-key";

    /** the shared key alias */
    private static final String SHARED_KEY_ALIAS =
            IdentityServer.getInstance().getProperty(SHARED_KEY_PROPERTY, DEFAULT_SHARED_KEY_ALIAS);

    /** the registered parent router-path for self-service flows */
    static final String ROUTER_PREFIX = "selfservice";

    /** this config key is present if the config represents a self-service process */
    private static final String STAGE_CONFIGS = "stageConfigs";

    /** config key present if config requires KBA questions */
    private static final String KBA_CONFIG = "kbaConfig";

    private static final String IDP_DATA = "idpData";

    // ----- Declarative Service Implementation

    /**
     * Use the external servlet connection factory so that self-service requests are subject to authz rules
     * as "external" requests.
     */
    @Reference(policy = ReferencePolicy.STATIC, target = ServerConstants.EXTERNAL_ROUTER_SERVICE_PID_FILTER)
    private ConnectionFactory connectionFactory;

    /** Enhanced configuration service. */
    @Reference(policy = ReferencePolicy.DYNAMIC)
    private volatile EnhancedConfig enhancedConfig;

    /** The KBA Configuration. */
    @Reference(policy = ReferencePolicy.STATIC)
    private KbaConfiguration kbaConfiguration;

    /** The shared key service. Used to get the shared key for self service. */
    @Reference
    private SharedKeyService sharedKeyService;

    private volatile IdentityProviderService identityProviderService;

    @Reference(
            name = "identityProviderService",
            policy = ReferencePolicy.DYNAMIC,
            cardinality = ReferenceCardinality.OPTIONAL,
            unbind = "unbindIdentityProviderService")
    synchronized void bindIdentityProviderService(IdentityProviderService identityProviderService)
            throws IdentityProviderServiceException {
        this.identityProviderService = identityProviderService;
        // no-op until activated; otherwise the rebuild registers this listener on the new service
        identityProviderConfigChanged();
    }

    synchronized void unbindIdentityProviderService(IdentityProviderService identityProviderService)
            throws IdentityProviderServiceException {
        // the listener name needs the component context: without one, nothing was registered
        if (context != null) {
            identityProviderService.unregisterIdentityProviderListener(this);
        }
        // DS replaces a dynamic 0..1 reference by binding the new service before unbinding the old one
        if (this.identityProviderService == identityProviderService) {
            this.identityProviderService = null;
            identityProviderConfigChanged();
        }
    }

    @Reference(policy = ReferencePolicy.STATIC)
    private PropertyMappingService mappingService;

    private Dictionary<String, Object> properties = null;
    private JsonValue config;
    private RequestHandler processService;
    private ServiceRegistration<RequestHandler> serviceRegistration = null;
    private ComponentContext context;
    private ProgressStageProvider progressStageProvider;

    @Activate
    synchronized void activate(ComponentContext context) throws Exception {
        this.context = context;
        LOGGER.debug("Activating Service with configuration {}", context.getProperties());
        try {
            config = enhancedConfig.getConfigurationAsJson(context);
            // begin service registration prep

            String factoryPid = enhancedConfig.getConfigurationFactoryPid(context);
            if (StringUtils.isBlank(factoryPid)) {
                throw new IllegalArgumentException("Configuration must have property: "
                        + ServerConstants.CONFIG_FACTORY_PID);
            }

            // context.getProperties() is unmodifiable, so make a copy to add router prefix
            properties = ComponentContextUtil.getModifiableProperties(context);
            properties.put(ServerConstants.ROUTER_PREFIX,
                    resourcePath(ROUTER_PREFIX).concat(resourcePath(factoryPid)).toString());
            progressStageProvider = newProgressStageProvider(newHttpClient());
            identityProviderConfigChanged();

        } catch (Exception ex) {
            LOGGER.warn("Configuration invalid, can not start self-service.", ex);
            // DS calls no deactivate after a failed activate: drop the listener amendConfig may have
            // registered, and leave no configuration for a later provider change to rebuild from
            config = null;
            if (identityProviderService != null) {
                identityProviderService.unregisterIdentityProviderListener(this);
            }
            throw ex;
        }
        LOGGER.info("Self-service started.");
    }

    void amendConfig(final JsonValue config) throws ResourceException {
        final IdentityProviderService identityProviderService = this.identityProviderService;
        for (JsonValue stageConfig : config.get(STAGE_CONFIGS)) {
            if (stageConfig.isDefined(KBA_CONFIG)) {
                // overwrite kbaConfig with config from KBA config service
                stageConfig.put(KBA_CONFIG, kbaConfiguration.getConfig().getObject());
            } else if (SocialUserDetailsConfig.NAME.equals(stageConfig.get("name").asString())) {
                // add oauth provider config; without the service, replace the providers of a previously
                // bound one, since this config is amended in place
                final List<ProviderConfig> providers;
                if (identityProviderService != null) {
                    identityProviderService.registerIdentityProviderListener(this);
                    providers = FluentIterable.from(identityProviderService.getIdentityProviders())
                            .filter(providerEnabled)
                            .toList();
                } else {
                    providers = Collections.emptyList();
                }
                stageConfig.put(IdentityProviderService.PROVIDERS,
                        ProviderConfigMapper.toJsonValue(providers).asList());
            }
        }

        // force storage type to stateless
        config.put("storage", "stateless");
    }

    private Client newHttpClient() throws HttpApplicationException {
        return new Client(
                new HttpClientHandler(
                        Options.defaultOptions()
                                .set(OPTION_LOADER, new Loader() {
                                    @Override
                                    public <S> S load(Class<S> service, Options options) {
                                        return service.cast(new AsyncHttpClientProvider());
                                    }
                                })));
    }

    private ProgressStageProvider newProgressStageProvider(final Client httpClient) {
        return new ProgressStageProvider() {

            @Override
            public ProgressStage<StageConfig> get(Class<? extends ProgressStage<StageConfig>> progressStageClass) {
                Constructor<?>[] constructors = progressStageClass.getConstructors();

                if (constructors.length > 1) {
                    throw new StageConfigException("Only expected one constructor for the configured progress stage "
                            + progressStageClass);
                }

                try {
                    Constructor<? extends ProgressStage<StageConfig>> constructor =
                            progressStageClass.getConstructor(constructors[0].getParameterTypes());

                    Object[] parameters = getParameters(constructor);
                    return guardRegistrationIdpData(progressStageClass, constructor.newInstance(parameters));

                } catch (NoSuchMethodException | InvocationTargetException |
                        IllegalAccessException | InstantiationException e) {
                    throw new StageConfigException("Unable to instantiate the configured progress stage", e);
                }
            }

            private Object[] getParameters(Constructor<?> constructor) {
                Class<?>[] parameterTypes = constructor.getParameterTypes();
                Object[] parameters = new Object[parameterTypes.length];

                for (int i = 0; i < parameterTypes.length; i++) {
                    if (parameterTypes[i].equals(ConnectionFactory.class)) {
                        parameters[i] = connectionFactory;
                    } else if (parameterTypes[i].equals(Client.class)) {
                        parameters[i] = httpClient;
                    } else if (parameterTypes[i].equals(PropertyMappingService.class)) {
                        parameters[i] = mappingService;
                    } else {
                        throw new StageConfigException("Unexpected parameter type for configured progress stage "
                                + parameters[i]);
                    }
                }

                return parameters;
            }
        };
    }

    /**
     * Builds the anonymous process service for the current configuration.
     *
     * <p>Kept apart from the {@link SelfServiceInputSanitizer} which wraps it, so that the
     * wrapping itself can be pinned by a test without standing up the whole process. Nothing but
     * the sanitized handler may be published: the process service is reached by anonymous callers.
     *
     * @return the process service to be published behind the sanitizer
     */
    RequestHandler newProcessService() {
        return JsonAnonymousProcessServiceBuilder.newBuilder()
                .withClassLoader(this.getClass().getClassLoader())
                .withJsonConfig(config)
                .withStageConfigMapping(SocialUserDetailsConfig.NAME, SocialUserDetailsConfig.class)
                .withProgressStageProvider(progressStageProvider)
                .withTokenHandlerFactory(newTokenHandlerFactory())
                .withProcessStore(newProcessStore())
                .build();
    }

    private static ProgressStage<StageConfig> guardRegistrationIdpData(
            Class<?> stageClass, ProgressStage<StageConfig> delegate) {
        final boolean userDetails = UserDetailsStage.class.equals(stageClass);
        if (!userDetails && !UserRegistrationStage.class.equals(stageClass)) {
            return delegate;
        }
        return new ProgressStage<StageConfig>() {
            @Override
            public JsonValue gatherInitialRequirements(ProcessContext context, StageConfig config)
                    throws ResourceException {
                return delegate.gatherInitialRequirements(context, config);
            }

            @Override
            public StageResponse advance(ProcessContext context, StageConfig config) throws ResourceException {
                if (userDetails ? context.getInput().get(USER_FIELD).isDefined(IDP_DATA)
                        : hasUnverifiedIdpData(context)) {
                    throw new BadRequestException("idpData is reserved for verified identity provider data");
                }
                return delegate.advance(context, config);
            }
        };
    }

    private static boolean hasUnverifiedIdpData(ProcessContext context) {
        final JsonValue user = context.getState(USER_FIELD);
        if (user == null || user.get(IDP_DATA).isNull()) {
            return false;
        }
        // Old snapshots can still contain client input. The social stage stores the verified IdP data separately.
        final JsonValue verifiedIdpData = context.getState(IDP_DATA);
        return verifiedIdpData == null || !verifiedIdpData.isEqualTo(user.get(IDP_DATA));
    }

    private SnapshotTokenHandlerFactory newTokenHandlerFactory() {
        return new SnapshotTokenHandlerFactory() {
            @Override
            public SnapshotTokenHandler get(SnapshotTokenConfig snapshotTokenConfig) {
                switch (snapshotTokenConfig.getType()) {
                    case JwtTokenHandlerConfig.TYPE:
                        return createJwtTokenHandler((JwtTokenHandlerConfig) snapshotTokenConfig);
                    default:
                        throw new IllegalArgumentException("Unknown type " + snapshotTokenConfig.getType());
                }
            }
        };
    }

    private JwtTokenHandler createJwtTokenHandler(final JwtTokenHandlerConfig jwtTokenHandlerConfig) {
        try {
            // pull the shared key in from the keystore
            final Key key = sharedKeyService.getSharedKey(SHARED_KEY_ALIAS);
            final String sharedKey = Base64.encode(key.getEncoded());
            final SigningHandler signingHandler = new SigningManager().newHmacSigningHandler(sharedKey.getBytes());

            return new JwtTokenHandler(
                    jwtTokenHandlerConfig.getJweAlgorithm(),
                    jwtTokenHandlerConfig.getEncryptionMethod(),
                    sharedKeyService.getKeyPair(SELF_SERVICE_CERT_ALIAS),
                    jwtTokenHandlerConfig.getJwsAlgorithm(),
                    signingHandler,
                    jwtTokenHandlerConfig.getTokenLifeTimeInSeconds());
        } catch (Exception e) {
            throw new RuntimeException("Unable to read selfservice shared key or create key pair for encryption", e);
        }
    }

    private ProcessStore newProcessStore() {
        return new ProcessStore() {
            final Map<String, JsonValue> store = new HashMap<>();
            @Override
            public void add(String s, JsonValue jsonValue) {
                store.put(s, jsonValue);
            }

            @Override
            public JsonValue remove(String s) {
                return store.remove(s);
            }
        };
    }

    @Deactivate
    synchronized void deactivate(ComponentContext compContext) {
        LOGGER.debug("Deactivating Service {}", compContext.getProperties());
        try {
            unregisterServiceRegistration();
            if (identityProviderService != null) {
                identityProviderService.unregisterIdentityProviderListener(this);
            }
        } catch (IllegalStateException e) {
            /* Catch if the service was already removed */
            serviceRegistration = null;
        } finally {
            processService = null;
            config = null;
            LOGGER.info("Self-service stopped.");
        }
    }

    private void unregisterServiceRegistration() {
        if (null != serviceRegistration) {
            serviceRegistration.unregister();
            serviceRegistration = null;
        }
    }

    /** Implementation of IdentityProviderListener */

    @Override
    public String getListenerName() {
        return ComponentContextUtil.getFullPid(context);
    }

    @Override
    public synchronized void identityProviderConfigChanged()
            throws IdentityProviderServiceException {
        // runs on DS bind threads too: serialize the unregister/register pair below,
        // and ignore a change that arrives after deactivate
        if (config == null) {
            LOGGER.debug("No configuration for {}", PID);
            return;
        }
        LOGGER.debug("Configuring {} with changes from IdentityProviderConfig {}", PID,
                identityProviderService != null
                        ? identityProviderService.getIdentityProviders()
                        : Collections.emptyList());
        unregisterServiceRegistration();
        try {
            amendConfig(config);
        } catch (ResourceException e) {
            LOGGER.debug("Error in configuration for SelfService.", e);
            throw new IdentityProviderServiceException(e.getMessage(), e);
        }
        // create self-service request handler, behind the sanitizer that keeps request supplied
        // idpData out of the process - only the identity provider response may provide it
        processService = new SelfServiceInputSanitizer(newProcessService());

        // service registration - register the AnonymousProcessService directly as a RequestHandler
        serviceRegistration = context.getBundleContext().registerService(
                RequestHandler.class, processService, properties);
    }


}
