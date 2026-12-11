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

/**
 * Tests the identity provider relationships built by ui/onCreateUser.js and ui/onUpdateUser.js.
 *
 * The provider name is the key of an idpData entry and ends up in the resource path of the
 * managed object that holds the social profile. idpData arrives with self-service input, so a
 * provider name that no identity provider configuration declares must never be honoured -
 * otherwise "user" names managed/user and an anonymous registrant writes an arbitrary account.
 */
exports.test = function () {
    // the openidm and logger bindings the scripts under test use are resolved against the shared
    // top-level scope; a module only sees it as the prototype of its own scope
    var globalScope = Object.getPrototypeOf((new Function("return this;"))()),
        onCreateUser = require("ui/onCreateUser"),
        onUpdateUser = require("ui/onUpdateUser"),
        created = [],
        deleted = [],
        existingRelationships = [],
        // every provider configuration the scripts under test looked up, by provider name
        readsOfProviderConfig = [],
        // the format of every warning the scripts under test logged
        warnings = [],
        // what a read of the identityProviders resource answers; switchable, because the
        // deployment without an identity provider service is the one the advisory's PoC ran on
        identityProviders = function () {
            return { "providers": [ { "name": "google" } ] };
        },
        // the provider configurations this deployment holds, by provider name; switchable,
        // because a deployment whose service reports nothing still has these
        providerConfigs = function () {
            return {};
        };

    withMocks(function () {
        createIgnoresUnconfiguredProvider();
        createHonoursConfiguredProvider();
        createKeepsConfiguredProviderNextToForgedOne();
        updateIgnoresUnconfiguredProvider();
        updateHonoursConfiguredProvider();
        updateKeepsConfiguredProviderNextToForgedOne();
        nothingHonouredWithoutIdentityProviderService();
        providerConfigurationIsHonouredWithoutTheService();
        providerConfigurationIsHonouredWhenTheServiceReadFails();
        providerConfigurationWithoutEnabledIsHonoured();
        disabledProviderConfigurationIsNotHonoured();
        unresolvedEnabledFlagIsNotHonoured();
        unreadableProviderConfigurationIsNotHonoured();
        failedReadIsLoggedAsAFailure();
        aNameWhichIsNoProviderNameIsNeverLookedUp();
        updateDoesNotLinkNoLongerEnabledProvider();
        updateKeepsExistingLinkOfNoLongerEnabledProvider();
        updateRemovesExistingLinkWhichIdpDataNoLongerNames();
    });
    testMappedProviderRelationships();

    /**
     * Installs the openidm/logger bindings the scripts under test expect, and restores whatever
     * was there before, so that the other modules of the test run are left untouched. The shared
     * scope carries neither property to begin with, so restoring means removing them again.
     */
    function withMocks(testCases) {
        var hadOpenidm = Object.prototype.hasOwnProperty.call(globalScope, "openidm"),
            hadLogger = Object.prototype.hasOwnProperty.call(globalScope, "logger"),
            previousOpenidm = globalScope.openidm,
            previousLogger = globalScope.logger,
            noop = function () {
            };

        globalScope.openidm = {
            read: function (resourcePath) {
                var configs = providerConfigs();

                if (resourcePath === "config/managed") {
                    return { objects: [{
                        name: "user",
                        schema: { properties: { idps: { items: { resourceCollection: [{ path: "managed/google" }] } } } }
                    }] };
                }
                if (resourcePath === "identityProviders") {
                    return identityProviders();
                }
                if (resourcePath.indexOf("config/identityProvider/") === 0) {
                    var name = resourcePath.substring("config/identityProvider/".length);

                    readsOfProviderConfig.push(name);
                    if (Object.prototype.hasOwnProperty.call(configs, name)) {
                        return configs[name];
                    }
                }
                // openidm.read answers a missing resource, or a missing route, with null
                return null;
            },
            create: function (resourcePath, id, content) {
                created.push({ "resourcePath": resourcePath, "id": id, "content": content });
                return content;
            },
            query: function () {
                return { "result": existingRelationships };
            },
            "delete": function (resourcePath, rev) {
                deleted.push({ "resourcePath": resourcePath, "rev": rev });
            }
        };
        globalScope.logger = {
            warn: function (format) {
                warnings.push(format);
            },
            info: noop,
            debug: noop,
            error: noop
        };

        try {
            testCases();
        } finally {
            if (hadOpenidm) {
                globalScope.openidm = previousOpenidm;
            } else {
                delete globalScope.openidm;
            }
            if (hadLogger) {
                globalScope.logger = previousLogger;
            } else {
                delete globalScope.logger;
            }
        }
    }

    function forgedIdpData() {
        // "user" is not an identity provider; unchecked it resolves to managed/user
        return {
            "user": {
                "subject": "forged-01",
                "rawProfile": {
                    "userName": "forged01",
                    "authzRoles": [ { "_ref": "repo/internal/role/openidm-admin" } ]
                }
            }
        };
    }

    function googleIdpData() {
        return {
            "google": {
                "subject": "google-42",
                "rawProfile": { "userName": "someone@example.com" }
            }
        };
    }

    /** Starts a case from a known state: nothing created, nothing deleted, no relationship yet. */
    function reset() {
        created = [];
        deleted = [];
        existingRelationships = [];
        readsOfProviderConfig = [];
        warnings = [];
    }

    function createIgnoresUnconfiguredProvider() {
        var object = { "_id": "canary01", "idpData": forgedIdpData() };

        reset();
        onCreateUser.createIdpRelationships(object);

        assertNothingCreated("onCreate must not create an object for an unconfigured provider");
        assertRefs(object.idps, [], "onCreate must not relate the user to an unconfigured provider");
    }

    function createHonoursConfiguredProvider() {
        var object = { "_id": "user01", "idpData": googleIdpData() };

        reset();
        onCreateUser.createIdpRelationships(object);

        assertCreated("managed/google", "google-42");
        assertRefs(object.idps, [ "managed/google/google-42" ],
            "onCreate must relate the user to a configured provider");
    }

    function createKeepsConfiguredProviderNextToForgedOne() {
        var idpData = forgedIdpData(),
            object = { "_id": "user02", "idpData": idpData };

        idpData.google = googleIdpData().google;
        reset();
        onCreateUser.createIdpRelationships(object);

        assertOnlyCreated("managed/google", "google-42",
            "onCreate must keep a configured provider next to an unconfigured one");
        assertRefs(object.idps, [ "managed/google/google-42" ],
            "onCreate must keep a configured provider next to an unconfigured one");
    }

    function updateIgnoresUnconfiguredProvider() {
        var object = { "_id": "canary01", "idpData": forgedIdpData() };

        reset();
        onUpdateUser.updateIdpRelationships(object);

        assertNothingCreated("onUpdate must not create an object for an unconfigured provider");
    }

    function updateHonoursConfiguredProvider() {
        var object = { "_id": "user01", "idpData": googleIdpData() };

        reset();
        onUpdateUser.updateIdpRelationships(object);

        assertCreated("managed/google", "google-42");
    }

    function updateKeepsConfiguredProviderNextToForgedOne() {
        var idpData = forgedIdpData(),
            object = { "_id": "user02", "idpData": idpData };

        idpData.google = googleIdpData().google;
        reset();
        onUpdateUser.updateIdpRelationships(object);

        assertOnlyCreated("managed/google", "google-42",
            "onUpdate must keep a configured provider next to an unconfigured one");
    }

    /**
     * The identity provider service requires a configuration to run, so in a deployment without
     * social identity providers - the one the advisory's PoC ran on - the read below has no route
     * to answer it. Every way that read can fail must drop every idpData entry.
     */
    function nothingHonouredWithoutIdentityProviderService() {
        withSources(
            [   // any failure of the read
                function () {
                    throw { "message": "identity provider service unavailable" };
                },
                // an answer without the providers property
                function () {
                    return {};
                },
                // no route: openidm.read answers a missing resource with null
                function () {
                    return null;
                }
            ],
            function () {
                [ forgedIdpData(), googleIdpData() ].forEach(function (idpData) {
                    var object = { "_id": "canary02", "idpData": idpData };

                    reset();
                    onCreateUser.createIdpRelationships(object);
                    assertNothingCreated(
                        "onCreate must not honour idpData without an identity provider service");
                    assertRefs(object.idps, [],
                        "onCreate must not relate the user without an identity provider service");

                    reset();
                    onUpdateUser.updateIdpRelationships(object);
                    assertNothingCreated(
                        "onUpdate must not honour idpData without an identity provider service");
                });
            });
    }

    /**
     * The service only reports the provider configurations it managed to bind. Where that
     * binding does not happen its answer is empty although the deployment has the provider
     * configured and enabled, and that configuration must still be honoured.
     */
    function providerConfigurationIsHonouredWithoutTheService() {
        var object = { "_id": "user03", "idpData": googleIdpData() };

        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                withConfigs({ "google": { "name": "google", "enabled": true } }, function () {
                    reset();
                    onCreateUser.createIdpRelationships(object);
                });
            });

        assertOnlyCreated("managed/google", "google-42",
            "onCreate must honour a provider the deployment configured");
        assertRefs(object.idps, [ "managed/google/google-42" ],
            "onCreate must relate the user to a provider the deployment configured");
    }

    /**
     * A deployment whose identity provider service cannot be read at all still has its provider
     * configurations, and those must still be honoured.
     */
    function providerConfigurationIsHonouredWhenTheServiceReadFails() {
        withSources(
            [ function () {
                throw { "message": "identity provider service unavailable" };
            }, function () {
                return {};
            }, function () {
                return null;
            } ],
            function () {
                withConfigs({ "google": { "name": "google", "enabled": true } }, function () {
                    var object = { "_id": "user06", "idpData": googleIdpData() };

                    reset();
                    onCreateUser.createIdpRelationships(object);
                    assertOnlyCreated("managed/google", "google-42",
                        "onCreate must fall back to the provider configuration when the service read fails");
                    assertRefs(object.idps, [ "managed/google/google-42" ],
                        "onCreate must relate the user through the provider configuration");

                    reset();
                    onUpdateUser.updateIdpRelationships(object);
                    assertOnlyCreated("managed/google", "google-42",
                        "onUpdate must fall back to the provider configuration when the service read fails");
                });
            });
    }

    /** The provider configuration defaults an absent enabled flag to true. */
    function providerConfigurationWithoutEnabledIsHonoured() {
        var object = { "_id": "user05", "idpData": googleIdpData() };

        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                withConfigs({ "google": { "name": "google" } }, function () {
                    reset();
                    onCreateUser.createIdpRelationships(object);
                });
            });

        assertOnlyCreated("managed/google", "google-42",
            "onCreate must honour a provider whose configuration leaves enabled at its default");
    }

    function disabledProviderConfigurationIsNotHonoured() {
        var object = { "_id": "user04", "idpData": googleIdpData() };

        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                withConfigs({ "google": { "name": "google", "enabled": false } }, function () {
                    reset();
                    onCreateUser.createIdpRelationships(object);
                });
            });

        assertNothingCreated("onCreate must not honour a provider the deployment disabled");
        assertRefs(object.idps, [], "onCreate must not relate the user to a disabled provider");
    }

    /**
     * The configuration is read raw. The service resolves "false" and a placeholder before it
     * decides, so neither may count as enabled here; "true" is what the service resolves too.
     */
    function unresolvedEnabledFlagIsNotHonoured() {
        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                [ "false", "&{idp.google.enabled}", null ].forEach(function (enabled) {
                    withConfigs({ "google": { "name": "google", "enabled": enabled } }, function () {
                        var object = { "_id": "user07", "idpData": googleIdpData() };

                        reset();
                        onCreateUser.createIdpRelationships(object);
                        assertNothingCreated("onCreate must not honour a provider whose enabled flag is "
                            + enabled);
                        assertRefs(object.idps, [], "onCreate must not relate the user to a provider "
                            + "whose enabled flag is " + enabled);
                    });
                });
                withConfigs({ "google": { "name": "google", "enabled": "true" } }, function () {
                    reset();
                    onCreateUser.createIdpRelationships({ "_id": "user07", "idpData": googleIdpData() });
                    assertOnlyCreated("managed/google", "google-42",
                        "onCreate must honour a provider whose enabled flag is \"true\"");
                });
            });
    }

    /** A configuration read which fails for any reason is no evidence of a configured provider. */
    function unreadableProviderConfigurationIsNotHonoured() {
        var configs = {};

        [ "user", "google" ].forEach(function (name) {
            Object.defineProperty(configs, name, {
                "enumerable": true,
                "get": function () {
                    throw { "message": "config service unavailable" };
                }
            });
        });
        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                withConfigs(configs, function () {
                    [ forgedIdpData(), googleIdpData() ].forEach(function (idpData) {
                        reset();
                        onCreateUser.createIdpRelationships({ "_id": "canary04", "idpData": idpData });
                        assertNothingCreated(
                            "onCreate must not honour a provider whose configuration cannot be read");

                        reset();
                        onUpdateUser.updateIdpRelationships({ "_id": "canary04", "idpData": idpData });
                        assertNothingCreated(
                            "onUpdate must not honour a provider whose configuration cannot be read");
                    });
                });
            });
    }

    /**
     * A failed read is logged as a failure; a missing identity provider service or provider
     * configuration is the ordinary case and is not.
     */
    function failedReadIsLoggedAsAFailure() {
        withSources(
            [ function () {
                throw { "message": "identity provider service unavailable" };
            } ],
            function () {
                reset();
                onCreateUser.createIdpRelationships({ "_id": "canary05", "idpData": googleIdpData() });
                assertWarnedOfFailedReads(1, "a failed identityProviders read must be logged once as a failure");
            });
        withSources(
            [ function () {
                return null;
            } ],
            function () {
                reset();
                onCreateUser.createIdpRelationships({ "_id": "canary05", "idpData": googleIdpData() });
                assertWarnedOfFailedReads(0, "a missing identity provider service must not be logged as a failure");
            });
    }

    /**
     * A key which cannot be a provider name is dropped before anything is looked up with it -
     * it would otherwise reach a resource path.
     */
    function aNameWhichIsNoProviderNameIsNeverLookedUp() {
        var object = {
            "_id": "canary03",
            "idpData": {
                "../managed/user": { "subject": "forged-02", "rawProfile": {} },
                "google/../user": { "subject": "forged-03", "rawProfile": {} }
            }
        };

        reset();
        onCreateUser.createIdpRelationships(object);

        assertNothingCreated("onCreate must not honour a key which is no provider name");
        if (readsOfProviderConfig.length !== 0) {
            throw {
                "message": "a key which is no provider name must not reach a resource path, but "
                + "identityProviders.js read config/identityProvider/" + readsOfProviderConfig[0]
            };
        }
    }

    /** A provider which is no longer enabled gets no new social profile object on update. */
    function updateDoesNotLinkNoLongerEnabledProvider() {
        withSources(
            [ function () {
                return { "providers": [] };
            } ],
            function () {
                withConfigs({ "google": { "name": "google", "enabled": false } }, function () {
                    reset();
                    onUpdateUser.updateIdpRelationships({ "_id": "user01", "idpData": googleIdpData() });
                });
            });

        assertNothingCreated("onUpdate must not create an object for a provider which is not enabled");
    }

    /**
     * Disabling a provider stops new social profile objects from being written, but the links a
     * user already has are none of the filter's business - they are removed only when idpData
     * stops naming the provider or marks it disabled.
     */
    function updateKeepsExistingLinkOfNoLongerEnabledProvider() {
        withSources(
            [ function () {
                // a read of identityProviders only answers with the providers which are enabled
                return { "providers": [] };
            } ],
            function () {
                withConfigs({ "google": { "name": "google", "enabled": false } }, function () {
                    reset();
                    existingRelationships = [ { "_ref": "managed/google/google-42", "_rev": "1" } ];
                    onUpdateUser.updateIdpRelationships({ "_id": "user01", "idpData": googleIdpData() });
                });
            });

        assertNothingDeleted("onUpdate must keep an existing link when its provider is not enabled");
    }

    function updateRemovesExistingLinkWhichIdpDataNoLongerNames() {
        reset();
        existingRelationships = [ { "_ref": "managed/google/google-42", "_rev": "1" } ];
        onUpdateUser.updateIdpRelationships({ "_id": "user01", "idpData": {} });

        assertDeleted("managed/google/google-42",
            "onUpdate must remove a link which idpData no longer names");
    }

    /** Runs the test body once per identityProviders answer, restoring the default afterwards. */
    function withSources(answers, testBody) {
        var configured = identityProviders;

        try {
            answers.forEach(function (answer) {
                identityProviders = answer;
                testBody();
            });
        } finally {
            identityProviders = configured;
        }
    }

    /** Runs the test body with the given provider configurations in place. */
    function withConfigs(configs, testBody) {
        var previous = providerConfigs;

        providerConfigs = function () {
            return configs;
        };
        try {
            testBody();
        } finally {
            providerConfigs = previous;
        }
    }

    function assertWarnedOfFailedReads(expected, message) {
        var failures = warnings.filter(function (format) {
            return format.indexOf("Could not read") === 0;
        });

        if (failures.length !== expected) {
            throw {
                "message": message + ", expected " + expected + " such warning(s), got " + failures.length
            };
        }
    }

    function assertNothingCreated(message) {
        if (created.length !== 0) {
            throw {
                "message": message + ", but it created " + created[0].resourcePath + "/" + created[0].id
            };
        }
    }

    function assertCreated(expectedResourcePath, expectedId) {
        var match = created.filter(function (call) {
            return call.resourcePath === expectedResourcePath && call.id === expectedId;
        });

        if (match.length !== 1) {
            throw {
                "message": "expected a single create of " + expectedResourcePath + "/" + expectedId
                + ", got " + created.length + " create(s)"
            };
        }
    }

    function assertOnlyCreated(expectedResourcePath, expectedId, message) {
        assertCreated(expectedResourcePath, expectedId);

        if (created.length !== 1) {
            throw {
                "message": message + ", and create nothing else, but it made " + created.length
                + " create(s): " + created.map(function (call) {
                    return call.resourcePath + "/" + call.id;
                }).join(",")
            };
        }
    }

    function assertNothingDeleted(message) {
        if (deleted.length !== 0) {
            throw {
                "message": message + ", but it deleted " + deleted[0].resourcePath
            };
        }
    }

    function assertDeleted(expectedResourcePath, message) {
        var match = deleted.filter(function (call) {
            return call.resourcePath === expectedResourcePath;
        });

        if (match.length !== 1) {
            throw {
                "message": message + ", expected a single delete of " + expectedResourcePath
                + ", got " + deleted.length + " delete(s)"
            };
        }
    }

    function assertRefs(idps, expectedRefs, message) {
        var refs = (idps || []).map(function (idp) {
            return idp._ref + "";
        });

        if (refs.join(",") !== expectedRefs.join(",")) {
            throw {
                "message": message + ", got <" + refs.join(",") + ">, expected <"
                + expectedRefs.join(",") + ">"
            };
        }
    }
};

function testMappedProviderRelationships() {
    var _ = require("lib/lodash"),
        created = [],
        removed = [],
        existing = [],
        identityProvidersAvailable = true,
        idpCollections = [
            { path: "managed/exampleProvider" },
            { path: "managed/disabledProvider" },
            { path: "managed/unknownProvider" }
        ],
        openidm = {
            read: function (path) {
                if (path === "identityProviders") {
                    if (!identityProvidersAvailable) {
                        throw {
                            message: "No IdP service",
                            javaException: new org.forgerock.json.resource.NotFoundException("No IdP service")
                        };
                    }
                    // The service exposes only currently enabled providers.
                    return { providers: [{ name: "exampleProvider" }, { name: "unmappedProvider" }] };
                }
                if (path === "config/managed") {
                    return { objects: [{
                        name: "user",
                        schema: { properties: { idps: { items: { resourceCollection: idpCollections } } } }
                    }] };
                }
                if (path.indexOf("config/identityProvider/") === 0) {
                    return null;
                }
                throw new Error("Unexpected read " + path);
            },
            query: function () {
                return { result: existing };
            },
            create: function (path, subject, content) {
                created.push({ path: path, subject: subject, content: content });
            },
            "delete": function (path, revision) {
                removed.push({ path: path, revision: revision });
            }
        },
        onCreate = loadModule("ui/onCreateUser"),
        onUpdate = loadModule("ui/onUpdateUser"),
        profile = { subject: "external-id", rawProfile: { displayName: "Example" } },
        user = {
            _id: "local-id",
            idpData: {
                exampleProvider: profile,
                disabledProvider: profile,
                unknownProvider: profile,
                unmappedProvider: profile
            }
        };

    onCreate.createIdpRelationships(user);
    assertEqual("registration creates only the active and mapped IdP record", created, [{
        path: "managed/exampleProvider",
        subject: "external-id",
        content: { displayName: "Example" }
    }]);
    assertEqual("registration links the new IdP record", user.idps, [{ _ref: "managed/exampleProvider/external-id" }]);

    created = [];
    onUpdate.updateIdpRelationships(user);
    assertEqual("linking creates only the active and mapped IdP record", created, [{
        path: "managed/exampleProvider",
        subject: "external-id",
        content: { user: { _ref: "managed/user/local-id" }, displayName: "Example" }
    }]);

    created = [];
    existing = [{ _ref: "managed/exampleProvider/external-id", _rev: "1" }];
    onUpdate.updateIdpRelationships({ _id: "local-id", idpData: { exampleProvider: profile } });
    assertEqual("an existing link is preserved", { created: created, removed: removed }, { created: [], removed: [] });

    onUpdate.updateIdpRelationships({ _id: "local-id", idpData: { exampleProvider: { enabled: false } } });
    assertEqual("unlinking removes the existing IdP record", removed, [{
        path: "managed/exampleProvider/external-id",
        revision: "1"
    }]);

    identityProvidersAvailable = false;
    existing = [];
    onCreate.createIdpRelationships(user);
    onUpdate.updateIdpRelationships(user);
    assertEqual("an absent IdP service prevents profile creation", created, []);
    assertEqual("an absent IdP service leaves no new relationships", user.idps, []);

    function assertEqual(description, actual, expected) {
        if (!_.isEqual(actual, expected)) {
            throw { message: description + ": got " + JSON.stringify(actual) + ", expected " + JSON.stringify(expected) };
        }
    }

    function loadModule(name) {
        if (name.indexOf("ui/") !== 0) {
            return require(name);
        }
        var stream = java.lang.Thread.currentThread().getContextClassLoader()
            .getResourceAsStream("bin/defaults/script/" + name + ".js"),
            exports = {};
        if (stream === null) {
            throw new Error("Script not found on the classpath: " + name);
        }
        try {
            var script = String(new java.lang.String(stream.readAllBytes(), "UTF-8"));
            new Function("exports", "require", "openidm", script)(exports, loadModule, openidm);
            return exports;
        } finally {
            stream.close();
        }
    }
}
