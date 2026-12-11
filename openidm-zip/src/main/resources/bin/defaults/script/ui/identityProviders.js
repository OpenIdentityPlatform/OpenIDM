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
 * Copyright 2026 3A Systems, LLC.
 */

(function () {

    /**
     * The shape a provider name must have before it is used at all. The name ends up in the
     * resource path of the managed object holding the social profile, so nothing that could
     * address something else is even looked up.
     */
    var PROVIDER_NAME = /^[a-zA-Z0-9_-]+$/,

        PROVIDER_CONFIG = "config/identityProvider/";

    /**
     * Reads a resource, answering null when it is not there or could not be read.
     *
     * openidm.read already answers a missing resource - or a missing route, as for the identity
     * provider service without a configuration - with null, so an exception is a real failure.
     * It is answered with null as well - the caller then honours no provider at all, which is
     * the safe direction - but it is logged as the failure it is, rather than being reported as
     * "not configured".
     *
     * @param resourcePath the resource to read
     * @returns {Object} the resource, or null when it does not exist or could not be read
     */
    function readOrNull(resourcePath) {
        try {
            return openidm.read(resourcePath);
        } catch (e) {
            logger.warn("Could not read {}, no idpData will be honoured because of it: {}",
                resourcePath, String((e && e.message) || e));
            return null;
        }
    }

    /**
     * The providers the identity provider service reports. The service requires a configuration
     * to run at all, and its read only answers with the providers which are enabled, so an
     * empty answer here means nothing is known from this source.
     *
     * @returns {Array} the provider names the service reports, possibly empty
     */
    function serviceProviderNames() {
        var response = readOrNull("identityProviders");

        if (!response || !response.providers) {
            return [];
        }

        return response.providers.map(function (provider) {
            return provider.name;
        });
    }

    /**
     * Whether the deployment holds a configuration for this provider and leaves it enabled.
     *
     * This is the configuration the administration writes when a social provider is turned on,
     * and it is consulted next to the service above because the service only reports the
     * provider configurations it managed to bind - on a deployment where that binding does not
     * happen its answer is empty even though the provider is configured and enabled.
     *
     * The configuration is read raw, with its &{...} placeholders unresolved, while the service
     * resolves them before it decides whether the provider is enabled. So only a flag which is
     * true as it stands - or absent, which the provider configuration defaults to true - counts
     * as enabled here; a flag which is a placeholder, whatever it would resolve to, does not,
     * and such a provider is honoured only through the service above.
     *
     * @param provider the provider name, already checked against PROVIDER_NAME
     * @returns {boolean} true when this deployment configured the provider and left it enabled
     */
    function isConfiguredProvider(provider) {
        var config = readOrNull(PROVIDER_CONFIG + provider);

        return !!config && (config.enabled === undefined || String(config.enabled) === "true");
    }

    /**
     * Keeps only those provider names which belong to a configured and enabled identity provider.
     *
     * The provider name is the key of an idpData entry and is used to build the resource path
     * of the managed object holding the social profile. idpData reaches the managed user hooks
     * straight from self-service input, so an unchecked name lets the caller pick the target
     * of that write - managed/user included, which turns self-registration into a way of
     * minting an arbitrary account. Only names the deployment itself configured and left
     * enabled are honoured.
     *
     * @param providerNames {Array} the provider names found in idpData
     * @returns {Array} the subset of providerNames belonging to a configured, enabled provider
     */
    exports.filterConfigured = function (providerNames) {
        var fromService = serviceProviderNames();

        return providerNames.filter(function (provider) {
            if (!PROVIDER_NAME.test(provider)) {
                logger.warn("Ignoring idpData for \"{}\", which is not a valid identity provider name",
                    provider);
                return false;
            }

            if (fromService.indexOf(provider) !== -1 || isConfiguredProvider(provider)) {
                return true;
            }

            logger.warn("Ignoring idpData for \"{}\", which is not a configured and enabled identity provider",
                provider);
            return false;
        });
    };

}());
