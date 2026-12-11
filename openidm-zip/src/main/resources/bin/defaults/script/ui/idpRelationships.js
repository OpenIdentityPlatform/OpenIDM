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
    var _ = require("lib/lodash"),
        identityProviders = require("ui/identityProviders");

    exports.enabledProviders = function (idpData, candidates) {
        var providerNames = candidates.filter(function (name) {
            var profile = idpData[name];
            return name && name !== "user" && name.indexOf("/") === -1 && profile && profile.enabled !== false
                && typeof profile.subject === "string" && profile.subject.length > 0;
        });
        if (providerNames.length === 0) {
            return [];
        }

        // The managed user relationship schema defines which collections may hold IdP profiles.
        var managedConfig = openidm.read("config/managed"),
            user = managedConfig && _.find(managedConfig.objects, { name: "user" }),
            properties = user && user.schema && user.schema.properties,
            idps = properties && properties.idps,
            collections = idps && idps.items && idps.items.resourceCollection;
        if (!collections || collections.length === 0) {
            return [];
        }

        var configuredPaths = _.pluck(collections, "path");
        return identityProviders.filterConfigured(providerNames.filter(function (name) {
            return configuredPaths.indexOf("managed/" + name) !== -1;
        }));
    };
}());
